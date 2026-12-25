from datetime import timedelta

from sqlalchemy import func, select

from open_learning.discovery_pilot import SOURCES, seed_sources
from open_learning.models import DiscoveredItem, Feed, now


def test_starter_sources_are_idempotent_and_due_for_polling(factory):
    seed_sources(factory)
    seed_sources(factory)

    with factory() as db:
        assert set(db.scalars(select(Feed.url))) == set(SOURCES)
        assert db.scalar(select(func.count(Feed.last_fetched_at))) == 0


def test_recommendations_match_interests_and_filter_live_updates(client, factory):
    seed_sources(factory)
    feeds = list(SOURCES)
    with factory.begin() as db:
        ids = dict(db.execute(select(Feed.url, Feed.id)).all())
        for title, source, path, days in [
            ("AI systems and the future of computing", feeds[0], "ai", 1),
            ("How a climate treaty changes energy markets", feeds[1], "climate", 0),
            ("AI morning update", feeds[5], "live-blog/ai", 0),
            ("AI, chips and software history", feeds[0], "old", 31),
            ("Duplicate climate article", feeds[7], "climate?utm_source=rss", 2),
        ]:
            db.add(
                DiscoveredItem(
                    feed_id=ids[source],
                    title=title,
                    url=f"https://publisher.example/{path}",
                    snippet="",
                    published_at=now() - timedelta(days=days),
                )
            )

    response = client.get("/api/v1/discover/picks", params={"interest": "technology"})
    assert response.status_code == 200
    assert response.headers["cache-control"] == "no-store"
    data = response.json()
    assert {"id": "technology", "label": "Technology"} in data["interests"]
    assert [pick["title"] for pick in data["items"]] == [
        "AI systems and the future of computing",
        "How a climate treaty changes energy markets",
    ]
    assert data["items"][0]["matched_interests"] == ["Technology"]
    assert data["items"][1]["matched_interests"] == []
