from datetime import timedelta

import pytest
from sqlalchemy import delete, select

from open_learning.discovery_pilot import SOURCES, article_key, seed_sources
from open_learning.models import DiscoveredItem, Feed, PickFeedback, now

PICKS = "/api/v1/discover/picks"
FEEDBACK = "/api/v1/discover/feedback"
ARS = "https://feeds.arstechnica.com/arstechnica/features"
CONVERSATION = "https://theconversation.com/global/articles.atom"


def add_article(factory, title, *, source=ARS, path=None, query=""):
    with factory.begin() as db:
        feed_id = db.scalar(select(Feed.id).where(Feed.url == source))
        item = DiscoveredItem(
            feed_id=feed_id,
            title=title,
            url=f"https://publisher.example/{path or title.replace(' ', '-')}{query}",
            snippet="A snippet",
            published_at=now(),
        )
        db.add(item)
        db.flush()
        return item.id


def rate(client, item_id, rating, **extra):
    return client.put(f"{PICKS}/{item_id}/feedback", json={"rating": rating, **extra})


def picks(client):
    return {pick["title"]: pick["rating"] for pick in client.get(PICKS).json()["items"]}


def age_feedback(factory, **delta):
    with factory.begin() as db:
        for row in db.scalars(select(PickFeedback)):
            row.rated_at = now() - timedelta(**delta)


@pytest.fixture(autouse=True)
def seeded(factory):
    seed_sources(factory)


@pytest.mark.parametrize("rating", ["worthwhile", "not_for_me"])
def test_rated_pick_keeps_its_place_then_leaves(client, factory, rating):
    first = add_article(factory, "AI chips")
    add_article(factory, "Quiet history", source=CONVERSATION)
    before = list(picks(client))
    assert rate(client, first, rating).status_code == 204
    after = picks(client)
    assert list(after) == before
    assert after == {"AI chips": rating, "Quiet history": None}

    age_feedback(factory, hours=13)
    assert picks(client) == {"Quiet history": None}


def test_rated_picks_do_not_take_slots_from_new_ones(client, factory):
    sources = list(SOURCES)
    old = [add_article(factory, f"Old {i}", source=sources[i]) for i in range(6)]
    for item in old:
        rate(client, item, "worthwhile")
    for i in range(6):
        add_article(factory, f"New {i}", source=sources[i])
    shown = picks(client)
    assert sorted(t for t, rating in shown.items() if rating is None) == [f"New {i}" for i in range(6)]
    assert sum(rating == "worthwhile" for rating in shown.values()) == 6


def test_video_pages_are_not_recommended(client, factory):
    add_article(factory, "A film", path="videos/film")
    assert picks(client) == {}


def test_rating_can_change_and_be_undone(client, factory):
    item = add_article(factory, "AI chips")
    rate(client, item, "worthwhile")
    rate(client, item, "not_for_me")
    assert picks(client) == {"AI chips": "not_for_me"}
    assert len(client.get(FEEDBACK).json()) == 1
    for _ in range(2):  # Undo is safe to repeat.
        assert client.delete(f"{PICKS}/{item}/feedback").status_code == 204
    assert picks(client) == {"AI chips": None}
    assert client.get(FEEDBACK).json() == []


def test_feedback_snapshot_survives_pruning_and_rediscovery(client, factory):
    item = add_article(factory, "AI chips", path="ai", query="?utm_source=rss")
    rate(client, item, "not_for_me", interests=["technology", "africa", "unknown"])
    with factory.begin() as db:
        db.execute(delete(DiscoveredItem))
    (row,) = client.get(FEEDBACK).json()
    assert row["rated_at"]
    assert {key: row[key] for key in row if key != "rated_at"} == {
        "item_id": item,
        "url": "https://publisher.example/ai",
        "title": "AI chips",
        "snippet": "A snippet",
        "publisher": "Ars Technica",
        "matched_interests": ["technology"],
        "rating": "not_for_me",
    }
    # A pick still on screen after pruning can change its rating.
    assert rate(client, item, "worthwhile").status_code == 204
    age_feedback(factory, days=40)
    add_article(factory, "AI chips again", path="ai")
    assert picks(client) == {}
    assert client.delete(f"{PICKS}/{item}/feedback").status_code == 204
    assert picks(client) == {"AI chips again": None}


def test_same_article_from_two_feeds_shares_one_rating(client, factory):
    first = add_article(factory, "AI chips", path="same")
    second = add_article(factory, "AI chips copy", path="same", source=CONVERSATION)
    rate(client, first, "worthwhile")
    rate(client, second, "not_for_me")
    (row,) = client.get(FEEDBACK).json()
    assert row["rating"] == "not_for_me"
    assert client.delete(f"{PICKS}/{first}/feedback").status_code == 204
    assert client.get(FEEDBACK).json() == []


def test_feedback_validation_auth_and_privacy(client, factory):
    item = add_article(factory, "AI chips")
    assert rate(client, "missing", "worthwhile").status_code == 404
    assert rate(client, item, "love it").status_code == 422
    assert rate(client, item, "worthwhile", note="secret").status_code == 422
    assert rate(client, item, "worthwhile", interests=["x"] * 101).status_code == 422
    assert client.get(FEEDBACK).headers["cache-control"] == "no-store"
    assert rate(client, item, "worthwhile").headers["cache-control"] == "no-store"
    client.headers.pop("Authorization")
    for method, path in (
        ("PUT", f"{PICKS}/{item}/feedback"),
        ("DELETE", f"{PICKS}/{item}/feedback"),
        ("GET", FEEDBACK),
    ):
        assert client.request(method, path).status_code == 401


def test_every_interest_can_be_selected(client):
    from open_learning.discovery_pilot import INTERESTS

    response = client.get(PICKS, params={"interest": list(INTERESTS)})
    assert response.status_code == 200


def test_removed_starter_feed_stays_removed_until_added_again(client, factory, monkeypatch):
    from open_learning import discovery
    from open_learning.feed_fetching import FeedResponse, ParsedFeed

    def urls():
        return {feed["url"] for feed in client.get("/api/v1/feeds").json()}

    ident = next(f["id"] for f in client.get("/api/v1/feeds").json() if f["url"] == ARS)
    assert client.delete(f"/api/v1/feeds/{ident}").status_code == 204
    seed_sources(factory)
    assert urls() == set(SOURCES) - {ARS}

    monkeypatch.setattr(
        discovery, "_fetch", lambda *a, **k: FeedResponse(ParsedFeed("Ars", ()))
    )
    assert client.post("/api/v1/feeds", json={"url": ARS}).status_code == 201
    with factory.begin() as db:
        db.execute(delete(Feed).where(Feed.url == ARS))  # Lost, not removed by the user.
    seed_sources(factory)
    assert urls() == set(SOURCES)


def test_article_key_normalizes_tracking_without_growing():
    key = article_key("https://a.example/x?b=1")
    for url in (
        "http://a.example/x/?utm_source=rss&b=1",
        "https://a.example/x?b=1&UTM_medium=feed#top",
    ):
        assert article_key(url) == key
    assert article_key("https://a.example/x?b=2") != key
    long = "https://a.example/x?q=" + "," * 2000
    assert len(article_key(long)) == len(long)
