"""Bundled sources and article recommendations for the discovery pilot."""

from collections import Counter
from datetime import UTC, timedelta
from urllib.parse import parse_qsl, urlsplit

from sqlalchemy import func, select, text

from .discovery import MAX_FEEDS, lock_sqlite_writes
from .models import DiscoveredItem, Feed, now
from .topics import TopicWeight, score_item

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
    "https://www.euractiv.com/feed/": ("Euractiv", {"europe", "world-affairs"}),
}


def seed_sources(factory):
    with factory.begin() as db:
        lock_sqlite_writes(db)
        if db.bind.dialect.name == "postgresql":
            # Serialize admission with manually subscribed feeds.
            db.execute(text("SELECT pg_advisory_xact_lock(73240606)"))
        urls = set(db.scalars(select(Feed.url)))
        missing = [url for url in SOURCES if url not in urls]
        db.add_all(
            Feed(url=url, title=SOURCES[url][0]) for url in missing[: max(0, MAX_FEEDS - len(urls))]
        )


def recommendations(db, interests):
    selected = [key for key in INTERESTS if key in interests]
    weights = {
        key: tuple(TopicWeight(term, 1, 0) for term in INTERESTS[key][1]) for key in selected
    }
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
    ranked = []
    for article, source_url in rows:
        path = urlsplit(article.url).path
        if "live-blog" in path or "liveblog" in path:
            continue
        publisher, coverage = SOURCES[source_url]
        matches = []
        published = article.published_at or article.created_at
        if published.tzinfo is None:
            published = published.replace(tzinfo=UTC)
        age_days = max(0, (current - published).days)
        score = max(0, 3 - age_days // 3)
        for key in selected:
            signals, _ = score_item(article, weights[key])
            if signals or key in coverage:
                matches.append(INTERESTS[key][0])
                score += min(signals, 4) + 2 * (key in coverage)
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
    picks, seen, counts = [], set(), Counter()
    for _, article, publisher, matches in ordered:
        url = urlsplit(article.url)
        query = tuple(
            (key, value)
            for key, value in parse_qsl(url.query, keep_blank_values=True)
            if not key.lower().startswith("utm_")
        )
        identity = url.netloc, url.path.rstrip("/"), query
        if identity in seen or counts[publisher] >= 2:
            continue
        seen.add(identity)
        counts[publisher] += 1
        picks.append(
            {
                "id": article.id,
                "title": article.title,
                "url": article.url,
                "publisher": publisher,
                "published_at": article.published_at,
                "matched_interests": matches,
            }
        )
        if len(picks) == 6:
            break
    return {
        "interests": [{"id": key, "label": value[0]} for key, value in INTERESTS.items()],
        "items": picks,
    }
