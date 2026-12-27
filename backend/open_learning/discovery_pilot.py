"""Bundled sources and article recommendations for the discovery pilot."""

from collections import Counter
from datetime import UTC, timedelta
from urllib.parse import urlsplit, urlunsplit

from fastapi import HTTPException
from sqlalchemy import delete, func, or_, select, text

from .discovery import MAX_FEEDS, lock_sqlite_writes
from .models import DiscoveredItem, Feed, PickFeedback, RemovedStarterFeed, now
from .topics import TopicWeight, score_item

# A rated pick keeps its place this long, so it can be undone and nothing new replaces it.
RATED_VISIBLE = timedelta(hours=12)

INTERESTS = {
    "technology": (
        "Technology",
        ("artificial intelligence", "ai", "chips", "computing", "software"),
    ),
    "world-affairs": (
        "World affairs",
        ("diplomacy", "treaty", "alliances", "sanctions", "elections", "security"),
    ),
    "economy": (
        "Economy & industry",
        ("trade", "supply chain", "industry", "markets", "manufacturing"),
    ),
    "climate": (
        "Energy & climate",
        ("climate", "energy", "electricity", "emissions", "renewables"),
    ),
    "science": ("Science & health", ("research", "medicine", "space", "physics", "public health")),
    "society": (
        "History & society",
        ("history", "culture", "education", "society", "demographics"),
    ),
    "security": ("Cybersecurity & privacy", ("cybersecurity", "encryption", "privacy", "malware")),
    "hardware": ("Chips & hardware", ("semiconductor", "chipmaking", "gpu", "processors")),
    "automation": ("Robotics & automation", ("robots", "automation", "robotics")),
    "platforms": ("Internet & platforms", ("social media", "platforms", "search engines")),
    "diplomacy": ("Diplomacy & alliances", ("diplomacy", "alliances", "treaty", "negotiations")),
    "elections": ("Elections & governance", ("election", "parliament", "governance", "voters")),
    "conflict": ("Conflict & security", ("security", "ceasefire", "military", "conflict")),
    "migration": ("Migration & demographics", ("migration", "refugees", "population", "fertility")),
    "trade": ("Trade & supply chains", ("trade", "tariffs", "supply chain", "shipping")),
    "markets": (
        "Macroeconomics & markets",
        ("inflation", "interest rates", "markets", "central bank"),
    ),
    "business": ("Business & competition", ("competition", "antitrust", "merger", "business")),
    "labor": ("Labor & the future of work", ("employment", "workers", "wages", "labor")),
    "industry": (
        "Manufacturing & infrastructure",
        ("manufacturing", "infrastructure", "factories"),
    ),
    "housing": ("Housing & cities", ("housing", "cities", "urban", "zoning")),
    "biology": ("Biology & medicine", ("biology", "medicine", "genetics", "clinical")),
    "health": ("Public health", ("public health", "vaccines", "epidemiology", "healthcare")),
    "space": ("Space & astronomy", ("astronomy", "space", "telescope", "planet")),
    "food": ("Food, water & agriculture", ("agriculture", "farming", "food", "water")),
    "psychology": ("Psychology & behavior", ("psychology", "cognition", "behaviour", "behavior")),
    "learning": ("Education & learning", ("education", "school", "learning", "universities")),
    "culture": ("Culture & media", ("culture", "journalism", "film", "media")),
    "law": ("Law & institutions", ("law", "courts", "judiciary", "institutions")),
    "asia": ("Asia & the Pacific", ("china", "india", "japan", "korea", "asean", "pacific")),
    "east-asia": ("East Asia", ("east asia", "china", "japan", "korea", "taiwan")),
    "south-asia": ("South Asia", ("south asia", "india", "pakistan", "bangladesh", "nepal")),
    "southeast-asia": (
        "Southeast Asia",
        ("southeast asia", "asean", "vietnam", "indonesia", "philippines"),
    ),
    "pacific": (
        "Oceania & the Pacific",
        ("oceania", "pacific islands", "australia", "new zealand"),
    ),
    "central-asia": (
        "Russia, Caucasus & Central Asia",
        ("russia", "caucasus", "central asia", "kazakhstan"),
    ),
    "africa": ("Sub-Saharan Africa", ("africa", "kenya", "nigeria", "ethiopia", "ghana")),
    "middle-east": (
        "Middle East & North Africa",
        ("middle east", "gulf", "iran", "egypt", "israel"),
    ),
    "americas": ("The Americas", ("latin america", "brazil", "mexico", "canada", "united states")),
    "latin-america": (
        "Latin America & the Caribbean",
        ("latin america", "caribbean", "brazil", "mexico", "argentina"),
    ),
    "north-america": ("North America", ("north america", "united states", "canada", "mexico")),
    "europe": ("Europe", ("europe", "european union", "ukraine", "germany", "france")),
}

GENERAL_NEWS_FEED = "https://www.aljazeera.com/xml/rss/all.xml"

# Labels describe each source's editorial coverage. Article text can match any interest.
SOURCES = {
    "https://feeds.arstechnica.com/arstechnica/features": (
        "Ars Technica",
        {"technology", "science"},
    ),
    "https://www.carbonbrief.org/feed": ("Carbon Brief", {"climate"}),
    "https://www.lowyinstitute.org/the-interpreter/rss.xml": (
        "The Interpreter",
        {"world-affairs", "asia"},
    ),
    "https://thediplomat.com/feed/": ("The Diplomat", {"world-affairs", "asia"}),
    "https://africanarguments.org/feed/": ("African Arguments", {"world-affairs", "africa"}),
    GENERAL_NEWS_FEED: ("Al Jazeera", {"world-affairs"}),
    "https://phenomenalworld.org/feed/": ("Phenomenal World", {"economy"}),
    "https://theconversation.com/global/articles.atom": ("The Conversation", set()),
    "https://www.quantamagazine.org/feed/": ("Quanta Magazine", {"science"}),
    "https://daily.jstor.org/feed/": ("JSTOR Daily", {"society"}),
    "https://globalvoices.org/-/world/latin-america/feed/": (
        "Global Voices",
        {"latin-america", "americas", "society"},
    ),
    "https://www.eurozine.com/feed/": ("Eurozine", {"europe", "society", "culture"}),
    "https://aeon.co/feed.rss": ("Aeon", {"society", "culture", "psychology"}),
    "https://psyche.co/feed.rss": ("Psyche", {"psychology", "learning"}),
    "https://undark.org/feed/": ("Undark", {"science", "health"}),
    "https://ourworldindata.org/atom.xml": ("Our World in Data", {"health", "economy", "food"}),
    "https://asteriskmag.com/feed": ("Asterisk", {"science", "technology"}),
    "https://publicdomainreview.org/rss.xml": ("The Public Domain Review", {"society", "culture"}),
    "https://www.noemamag.com/feed/": ("Noema", {"technology", "society"}),
    "https://news.mit.edu/rss/feed": ("MIT News", {"science", "technology", "automation"}),
}


def seed_sources(factory):
    with factory.begin() as db:
        lock_sqlite_writes(db)
        if db.bind.dialect.name == "postgresql":
            # Serialize admission with manually subscribed feeds.
            db.execute(text("SELECT pg_advisory_xact_lock(73240606)"))
        urls = set(db.scalars(select(Feed.url)))
        # Read after the feeds: a removal committed in between is then seen here.
        urls_removed = set(db.scalars(select(RemovedStarterFeed.url)))
        missing = [url for url in SOURCES if url not in urls | urls_removed]
        db.add_all(
            Feed(url=url, title=SOURCES[url][0]) for url in missing[: max(0, MAX_FEEDS - len(urls))]
        )


def article_key(url):
    """Identify an article by its https link without fragment, trailing slash or utm tracking.

    The query is filtered, never re-encoded: a longer key could exceed PostgreSQL's index limit.
    """
    parts = urlsplit(url)
    query = "&".join(
        part for part in parts.query.split("&") if not part.lower().startswith("utm_")
    )
    return urlunsplit(("https", parts.netloc, parts.path.rstrip("/"), query, ""))


def aware(value):
    return value.replace(tzinfo=UTC) if value.tzinfo is None else value


def interest_matches(article, coverage, interests):
    """Return {interest id: score} for the selected interests this article matches."""
    result = {}
    for key in INTERESTS:
        if key not in interests:
            continue
        signals, _ = score_item(article, [TopicWeight(term, 1, 0) for term in INTERESTS[key][1]])
        if signals or key in coverage:
            result[key] = min(signals, 4) + 2 * (key in coverage)
    return result


def lock_feedback(db):
    lock_sqlite_writes(db)
    if db.bind.dialect.name == "postgresql":
        db.execute(text("SELECT pg_advisory_xact_lock(73240607)"))


def rate_pick(db, item_id, rating, interests):
    lock_feedback(db)
    found = db.execute(
        select(DiscoveredItem, Feed)
        .join(Feed, Feed.id == DiscoveredItem.feed_id)
        .where(DiscoveredItem.id == item_id)
    ).first()
    if found is None:
        # The article was pruned while still on screen: its rating can change, not begin.
        row = db.scalar(select(PickFeedback).where(PickFeedback.item_id == item_id))
        if row is None:
            raise HTTPException(404, "Article not found")
        row.rating, row.rated_at = rating, now()
    else:
        article, feed = found
        publisher, coverage = SOURCES.get(feed.url, (feed.title, set()))
        db.merge(
            PickFeedback(
                url=article_key(article.url),
                item_id=article.id,
                title=article.title,
                snippet=article.snippet,
                publisher=publisher,
                matched_interests=list(interest_matches(article, coverage, interests)),
                rating=rating,
                rated_at=now(),
            )
        )
    db.commit()


def clear_feedback(db, item_id):
    lock_feedback(db)
    url = db.scalar(select(DiscoveredItem.url).where(DiscoveredItem.id == item_id))
    match = PickFeedback.item_id == item_id
    if url is not None:
        match = or_(match, PickFeedback.url == article_key(url))
    db.execute(delete(PickFeedback).where(match))
    db.commit()


def recommendations(db, interests):
    current = now()
    date = func.coalesce(DiscoveredItem.published_at, DiscoveredItem.created_at)
    rows = db.execute(
        select(DiscoveredItem, Feed.url)
        .join(Feed, Feed.id == DiscoveredItem.feed_id)
        .where(
            Feed.url.in_(SOURCES),
            DiscoveredItem.status == "new",
            date >= current - timedelta(days=30),
        )
        .order_by(date.desc(), DiscoveredItem.id)
    )
    feedback = {
        row.url: (row.rating, aware(row.rated_at))
        for row in db.execute(select(PickFeedback.url, PickFeedback.rating, PickFeedback.rated_at))
    }
    ranked = []
    for article, source_url in rows:
        path = urlsplit(article.url).path
        # Live blogs and video pages have too little text to learn from.
        if "live-blog" in path or "liveblog" in path or "/videos/" in path:
            continue
        _, rated_at = feedback.get(article_key(article.url), (None, current))
        if rated_at < current - RATED_VISIBLE:
            continue
        publisher, coverage = SOURCES[source_url]
        published = aware(article.published_at or article.created_at)
        age_days = max(0, (current - published).days)
        score = max(0, 3 - age_days // 3)
        found = interest_matches(article, coverage, interests)
        score += sum(found.values())
        matches = [INTERESTS[key][0] for key in found]
        if source_url == GENERAL_NEWS_FEED and not matches:
            # Fresh headlines from the general news wire should leave room for analysis.
            score -= 3
        ranked.append((score, article, publisher, matches))

    ranked.sort(key=lambda entry: -entry[0])
    # Reserve room for two unmatched recommendations when the catalog has them.
    matched = [entry for entry in ranked if entry[3]]
    other = [entry for entry in ranked if not entry[3]]
    exploratory = {}
    for entry in other:
        exploratory.setdefault(entry[2], entry)
    ordered = [*matched[:4], *list(exploratory.values())[:2], *ranked] if matched else ranked
    picks, seen, counts, unrated = [], set(), Counter(), 0
    for _, article, publisher, matches in ordered:
        identity = article_key(article.url)
        rating = feedback.get(identity, (None,))[0]
        if identity in seen or (rating is None and (counts[publisher] >= 2 or unrated == 6)):
            continue
        seen.add(identity)
        if rating is None:
            counts[publisher] += 1
            unrated += 1
        picks.append(
            {
                "id": article.id,
                "title": article.title,
                "url": article.url,
                "publisher": publisher,
                "published_at": article.published_at,
                "matched_interests": matches,
                "rating": rating,
            }
        )
    return {
        "interests": [{"id": key, "label": value[0]} for key, value in INTERESTS.items()],
        "items": picks,
    }
