"""recruiter-demo tickets 07 and 10: the recruiter page's content store and its reads.

`manage.py load_recruiter_content <dir>` and `GET /api/demo/session`,
`/api/demo/content`, `/api/demo/asset/<report|resume>`. Every string below is
obviously fake: real content lives in Kevin's private folder, never the repo.
"""

from __future__ import annotations

import json
from io import StringIO

import pytest
from django.core.cache import cache
from django.core.management import CommandError, call_command
from rest_framework.test import APIClient

from demo.content import CONTENT_SCHEMA, MODEL_NAME, problems, public_content
from demo.content_views import NO_CONTENT, NOT_A_READER, NOT_A_VISIT, NOT_SIGNED_IN
from demo.models import DemoCode, RecruiterContent
from household.demo import demo_household_name
from household.models import Household, HouseholdMember, User
from household.permissions import RECRUITER_VISIT_OVER
from household.tenancy import BOOTSTRAP_ID_ENV
from tests.conftest import _client_for

pytestmark = pytest.mark.django_db

FAKE_PDF = b"%PDF-1.4\n% fake resume for tests\n%%EOF\n"
FAKE_REPORT = b"<!doctype html><title>Fake report</title><p>Lorem ipsum report.</p>"


def fake_content() -> dict:
    return {
        "hero": {
            "title": "Test Person builds test things",
            "lead": "Lorem ipsum lead.",
            "facts": ["Fact one (fake)", "Fact two (fake)"],
        },
        "look_for": [{"title": "Look here", "body": "Lorem ipsum body."}],
        "work": {
            "title": "Fake case study",
            "intro": "Lorem ipsum intro.",
            "stats": [{"value": "42", "label": "fake widgets"}],
            "diagram_svg": "<svg xmlns='http://www.w3.org/2000/svg'></svg>",
            "diagram_caption": "A fake diagram.",
            "cards": [{"title": "Card", "body": "Lorem ipsum card."}],
        },
        "experience": [
            {"when": "2001 - 2002", "title": "Fake role", "bullets": ["Did fake work."]}
        ],
        "links": {
            "linkedin": "https://example.com/in/fake",
            "github": "https://example.com/fake",
            "email": "fake@example.com",
        },
        "profile": {
            "Experience": "Fake experience: three years of pretend work at Example Corp.",
            "Location": "Fakeville, Nowhere.",
        },
    }


def write_folder(path, content=None, *, report=True, resume=True):
    path.mkdir(parents=True, exist_ok=True)
    (path / "content.json").write_text(json.dumps(content or fake_content()), encoding="utf-8")
    if report:
        (path / "report.html").write_bytes(FAKE_REPORT)
    if resume:
        (path / "resume.pdf").write_bytes(FAKE_PDF)
    return path


def load_fake(tmp_path, **kw) -> str:
    out = StringIO()
    call_command("load_recruiter_content", str(write_folder(tmp_path / "c", **kw)), stdout=out)
    return out.getvalue()


@pytest.fixture(autouse=True)
def _fresh_throttle():
    cache.clear()
    yield
    cache.clear()


@pytest.fixture
def recruiter(db):
    Household.objects.create(name="Demo")
    _row, code = DemoCode.rotate()
    browser = APIClient()
    entered = browser.post("/api/demo/enter", {"code": code, "ref": "acme"}, format="json")
    assert entered.status_code == 201, entered.data
    return browser


@pytest.fixture
def plain_member(household_a):
    user = User.objects.create_user(email="member@example.com", password="x")
    HouseholdMember.objects.create(user=user, household=household_a, role=HouseholdMember.MEMBER)
    return _client_for(user)


# =============================================================================
# The command
# =============================================================================


def test_the_command_loads_content_and_both_files(tmp_path):
    said = load_fake(tmp_path)
    row = RecruiterContent.current()
    # Stored as written, plus the profile's own section order (Postgres reorders object keys).
    assert row.content == {**fake_content(), "profile_order": list(fake_content()["profile"])}
    assert bytes(row.report) == FAKE_REPORT
    assert bytes(row.resume) == FAKE_PDF
    assert row.resume_content_type == "application/pdf"
    assert "Created the recruiter content" in said
    assert "Experience, Location" in said
    assert f"resume.pdf: loaded, {len(FAKE_PDF)} bytes." in said


def test_a_reload_replaces_in_place_and_clears_a_file_no_longer_there(tmp_path):
    load_fake(tmp_path)
    content = fake_content() | {"links": {"linkedin": "a", "github": "b", "email": "c"}}
    said = load_fake(tmp_path / "second", content=content, resume=False)
    assert RecruiterContent.objects.count() == 1
    row = RecruiterContent.current()
    assert row.content["links"]["email"] == "c"
    assert row.resume is None and row.report is not None
    assert "Replaced" in said and "resume.pdf: not in the folder" in said


def test_the_files_are_optional(tmp_path):
    load_fake(tmp_path, report=False, resume=False)
    row = RecruiterContent.current()
    assert row.report is None and row.resume is None


def test_a_bad_content_json_loads_nothing_and_names_every_path(tmp_path):
    content = fake_content()
    del content["hero"]["lead"]
    content["work"]["stats"] = [{"value": 3, "label": "x"}]
    content["profile"]["Salary"] = 100
    with pytest.raises(CommandError) as raised:
        load_fake(tmp_path, content=content)
    message = str(raised.value)
    assert message.startswith("Nothing was loaded.")
    assert "hero: 'lead' is a required property" in message
    assert "work/stats/0/value" in message
    assert "profile/Salary" in message
    assert RecruiterContent.objects.count() == 0


def test_missing_content_json_and_a_fake_pdf_refuse(tmp_path):
    folder = tmp_path / "empty"
    folder.mkdir()
    with pytest.raises(CommandError, match="content.json does not exist"):
        call_command("load_recruiter_content", str(folder))
    write_folder(folder, resume=False)
    (folder / "resume.pdf").write_bytes(b"not a pdf")
    with pytest.raises(CommandError, match="does not start like a PDF"):
        call_command("load_recruiter_content", str(folder))
    assert RecruiterContent.objects.count() == 0


def test_the_schema_requires_every_top_level_section():
    assert set(CONTENT_SCHEMA["required"]) == {
        "hero", "look_for", "experience", "links", "profile",
    }
    assert problems(fake_content()) == []
    assert problems(fake_content() | {"extra": 1})


def fake_phone() -> dict:
    return {
        "title": "Fake phone section",
        "intro": "Lorem ipsum phone intro.",
        "clips": [
            {
                "title": "Fake clip with video",
                "body": "Lorem ipsum clip.",
                "video": "/static/demo/fake.mp4",
                "poster": "/static/demo/fake.jpg",
                "captions": "/static/demo/fake.vtt",
            },
            {"title": "Fake clip, no video yet", "body": "Lorem ipsum placeholder."},
        ],
        "full_take": "/static/demo/fake-full.mp4",
    }


def test_name_and_phone_are_optional():
    assert "name" not in CONTENT_SCHEMA["required"]
    assert "phone" not in CONTENT_SCHEMA["required"]
    # Content written before either key existed still fits.
    assert problems(fake_content()) == []
    assert problems(fake_content() | {"name": "Test Person"}) == []


def test_a_phone_section_fits_with_and_without_its_optional_keys():
    assert problems(fake_content() | {"phone": fake_phone()}) == []
    bare = fake_phone()
    del bare["full_take"]
    bare["clips"] = [{"title": "Only a title", "body": "And a body."}]
    assert problems(fake_content() | {"phone": bare}) == []


def test_a_phone_section_refuses_unknown_and_missing_keys():
    unknown_clip = fake_phone()
    unknown_clip["clips"][0]["autoplay"] = True
    found = problems(fake_content() | {"phone": unknown_clip})
    assert len(found) == 1 and found[0].startswith("phone/clips/0:")

    unknown_top = fake_phone() | {"extra": "x"}
    assert problems(fake_content() | {"phone": unknown_top})

    no_body = fake_phone()
    del no_body["clips"][1]["body"]
    assert problems(fake_content() | {"phone": no_body})

    no_clips = fake_phone()
    del no_clips["clips"]
    assert problems(fake_content() | {"phone": no_clips})

    assert problems(fake_content() | {"name": 7})


# =============================================================================
# GET /api/demo/session
# =============================================================================


def test_session_answers_a_recruiter(recruiter):
    response = recruiter.get("/api/demo/session")
    assert response.status_code == 200
    assert response.data["role"] == "recruiter"
    assert response.data["ref"] == "acme"
    assert response.data["expires_at"] is not None


def test_session_ref_is_null_when_the_link_had_none(db):
    Household.objects.create(name="Demo")
    _row, code = DemoCode.rotate()
    browser = APIClient()
    browser.post("/api/demo/enter", {"code": code}, format="json")
    assert browser.get("/api/demo/session").data["ref"] is None


def test_session_refuses_everyone_else(token_a, plain_member):
    assert token_a.get("/api/demo/session").data == {"detail": NOT_A_VISIT}
    assert token_a.get("/api/demo/session").status_code == 403
    assert plain_member.get("/api/demo/session").status_code == 403
    anonymous = APIClient().get("/api/demo/session")
    assert anonymous.status_code == 403
    assert anonymous.data == {"detail": NOT_SIGNED_IN, "code": "not_signed_in"}


# =============================================================================
# GET /api/demo/content and /api/demo/asset/<kind>
# =============================================================================


def test_content_404s_in_words_before_anything_is_loaded(recruiter):
    response = recruiter.get("/api/demo/content")
    assert response.status_code == 404
    assert response.data == {"detail": NO_CONTENT}


def test_content_is_served_without_the_profile(recruiter, tmp_path):
    load_fake(tmp_path)
    response = recruiter.get("/api/demo/content")
    assert response.status_code == 200
    expected = {k: v for k, v in fake_content().items() if k != "profile"}
    expected["assets"] = {
        "report": "/api/demo/asset/report",
        "resume": "/api/demo/asset/resume",
        "resume_image": None,
    }
    assert response.json() == expected
    assert "pretend work" not in response.content.decode()


def test_name_and_phone_are_served_without_the_profile(recruiter, tmp_path):
    content = fake_content() | {"name": "Test Person", "phone": fake_phone()}
    load_fake(tmp_path, content=content)
    served = recruiter.get("/api/demo/content").json()
    assert served["name"] == "Test Person"
    assert served["phone"] == fake_phone()
    assert "profile" not in served
    assert public_content(content) == {k: v for k, v in content.items() if k != "profile"}


def test_assets_are_null_when_not_loaded(recruiter, tmp_path):
    load_fake(tmp_path, report=False, resume=False)
    assets = recruiter.get("/api/demo/content").json()["assets"]
    assert assets == {"report": None, "resume": None, "resume_image": None}
    missing = recruiter.get("/api/demo/asset/resume")
    assert missing.status_code == 404
    assert missing.data["detail"].startswith("Nothing was read.")


def test_the_report_is_sandboxed_and_the_resume_downloads(recruiter, tmp_path):
    load_fake(tmp_path)
    report = recruiter.get("/api/demo/asset/report")
    assert report.status_code == 200
    assert report.content == FAKE_REPORT
    assert report["Content-Type"].startswith("text/html")
    assert report["Content-Security-Policy"] == "sandbox allow-scripts"
    assert report["X-Content-Type-Options"] == "nosniff"
    resume = recruiter.get("/api/demo/asset/resume")
    assert resume.status_code == 200
    assert resume.content == FAKE_PDF
    assert resume["Content-Type"] == "application/pdf"
    assert resume["Content-Disposition"] == 'attachment; filename="Kevin-Win-Resume.pdf"'
    assert resume["X-Content-Type-Options"] == "nosniff"
    assert recruiter.get("/api/demo/asset/other").status_code == 404


def test_an_owner_may_preview(token_a, tmp_path):
    load_fake(tmp_path)
    assert token_a.get("/api/demo/content").status_code == 200
    assert token_a.get("/api/demo/asset/resume").status_code == 200


def test_the_engine_owner_still_previews_in_the_DEPLOYED_shape(token_a, tmp_path, monkeypatch):
    """The preview the new fence must not take away, in the shape the live
    engine actually has: no `LEGION_BOOTSTRAP_HOUSEHOLD_ID`, the demo's one
    shared seeded household beside Kevin's, and per-visit copies on top.

    `is_engine_owner` answers through `resolve_default_household`, so a
    resolver that counted either demo shape as a family's would answer None
    here and turn all three routes 403 - the engine's own owner locked out of
    his own page by the fence meant to narrow it to him. The test above runs
    with the bootstrap id set and so cannot see that; this one deletes it
    first, which is the whole point of the pair.
    """
    monkeypatch.delenv(BOOTSTRAP_ID_ENV, raising=False)
    Household.objects.create(name=demo_household_name())
    Household.objects.create(name="Demo visit zz", is_demo_visit=True)
    load_fake(tmp_path)

    for path in ("/api/demo/content", "/api/demo/asset/report", "/api/demo/asset/resume"):
        assert token_a.get(path).status_code == 200, path


def test_an_owner_of_a_SECOND_household_may_not_preview(token_b, tmp_path):
    """The preview is the ENGINE household's owner's, not any owner's
    (2026-11-24, `household.permissions.is_engine_owner`).

    `token_b` owns household B (ADR 0045: one engine holds more than one
    family, and Kevin's parents' is coming). The page carries no household of
    its own - it is one person's resume, report and clips - so an unqualified
    owner check handed a second family's owner the resume PDF and the report
    HTML. They get the plain member's refusal now, and the file's bytes never
    appear in the body.
    """
    load_fake(tmp_path)
    paths = (
        "/api/demo/content",
        "/api/demo/asset/report",
        "/api/demo/asset/resume",
        # The third route the class guards. Its file is not loaded here, so on
        # the old check this answered 404 rather than 403 - still proof the
        # fence let them past it.
        f"/api/demo/media/{MODEL_NAME}",
    )
    for path in paths:
        refused = token_b.get(path)
        assert refused.status_code == 403 and refused.data == {"detail": NOT_A_READER}, path
        assert FAKE_PDF not in refused.content and FAKE_REPORT not in refused.content, path


def test_a_plain_member_and_a_stranger_are_refused(plain_member, tmp_path):
    load_fake(tmp_path)
    for path in ("/api/demo/content", "/api/demo/asset/report", "/api/demo/asset/resume"):
        refused = plain_member.get(path)
        assert refused.status_code == 403 and refused.data == {"detail": NOT_A_READER}, path
        anonymous = APIClient().get(path)
        assert anonymous.status_code == 403, path
        assert FAKE_PDF not in anonymous.content


def test_a_recruiter_whose_visit_ended_is_refused(recruiter, tmp_path):
    from household.models import DeviceToken

    load_fake(tmp_path)
    DeviceToken.objects.filter(user__email__endswith="@demo.invalid").update(revoked_at=_now())
    for path in ("/api/demo/content", "/api/demo/session", "/api/assistant/companion"):
        ended = recruiter.get(path)
        assert ended.status_code == 403, path
        assert ended.json() == {"detail": RECRUITER_VISIT_OVER, "code": "demo_visit_ended"}, path


def test_a_recruiter_reads_its_companion_as_alfred(recruiter):
    from assistant import personas

    response = recruiter.get("/api/assistant/companion")
    assert response.status_code == 200, response.data
    assert response.data["name"] == personas.ALFRED.default_name
    assert response.data["voice_name"] == personas.ALFRED.suggested_voice


def _now():
    from django.utils import timezone

    return timezone.now()


# =============================================================================
# about_kevin (ticket 10): recruiters only, answers only from the profile
# =============================================================================


def _tool(client, name, args=None):
    return client.post("/api/assistant/tool", {"name": name, "args": args or {}}, format="json")


def test_about_kevin_returns_the_profile_sections(recruiter, tmp_path):
    load_fake(tmp_path)
    response = _tool(recruiter, "about_kevin")
    assert response.status_code == 200, response.data
    assert response.data["is_error"] is False
    text = response.data["text"]
    assert "Experience:\nFake experience: three years of pretend work" in text
    assert "Location:\nFakeville, Nowhere." in text
    assert "Kevin hasn't shared that here; ask him directly" in text
    # Nothing outside `profile` rides along.
    assert "Fake case study" not in text


def test_about_kevin_with_nothing_loaded_says_so_in_words(recruiter):
    response = _tool(recruiter, "about_kevin")
    assert response.status_code == 200
    assert response.data["is_error"] is True
    assert response.data["text"].startswith("Nothing was read.")
    assert "Kevin hasn't shared that here; ask him directly" in response.data["text"]


def test_about_kevin_refuses_extra_arguments(recruiter, tmp_path):
    load_fake(tmp_path)
    response = _tool(recruiter, "about_kevin", {"section": "salary"})
    assert response.data["is_error"] is True
    assert "Nothing was read" in response.data["text"]


def test_about_kevin_is_never_offered_to_a_member(household_user, tmp_path):
    from assistant.surface import tools_for
    from engine_mcp.tools import TOOLS_BY_NAME

    load_fake(tmp_path)
    assert "about_kevin" not in TOOLS_BY_NAME  # so /mcp never lists it
    assert "about_kevin" not in [t.name for t in tools_for(household_user)]
    web = APIClient()
    web.force_login(household_user)
    response = _tool(web, "about_kevin")
    assert response.status_code == 400
    assert response.data["detail"].startswith("Nothing was read or written.")
    assert "pretend work" not in str(response.data)


def test_about_kevin_is_declared_to_a_recruiter_with_its_rule():
    from assistant.surface import recruiter_tools

    tool = {t.name: t for t in recruiter_tools()}["about_kevin"]
    assert "Kevin hasn't shared that here; ask him directly" in tool.description
    assert not tool.writes


def test_the_legion_section_is_optional_and_closed():
    assert problems(fake_content()) == []
    good = dict(
        fake_content(),
        legion={"title": "How", "intro": "It", "parts": [{"title": "a", "body": "b"}]},
    )
    assert problems(good) == []
    bad = dict(fake_content(), legion={"title": "How", "intro": "It", "parts": [], "extra": 1})
    assert problems(bad)


# =============================================================================
# The Projects strip and the project sections (Kevin, 2026-11-05)
# =============================================================================


def fake_projects() -> dict:
    """A strip of three (anchor, anchor, no link) and one project section with a media slot."""
    return {
        "legion": {"title": "How", "intro": "It", "parts": [{"title": "a", "body": "b"}]},
        "projects": [
            {"title": "Fake project one", "line": "Lorem ipsum, this page.", "href": "#legion"},
            {"title": "Fake project two", "line": "Lorem ipsum dashboard.", "href": "#fake-two"},
            {"title": "Fake project three", "line": "Lorem ipsum, in progress."},
        ],
        "project_sections": [
            {
                "id": "fake-two",
                "title": "Fake project two",
                "intro": "Lorem ipsum intro.",
                "parts": [{"title": "Part", "body": "Lorem ipsum part."}],
                "media": {"note": "Video coming soon."},
            }
        ],
    }


def test_content_without_projects_still_fits_and_with_them_fits_too():
    assert "projects" not in CONTENT_SCHEMA["required"]
    assert "project_sections" not in CONTENT_SCHEMA["required"]
    assert problems(fake_content()) == []
    assert problems(fake_content() | fake_projects()) == []
    # The LinkedIn shape (no work section) with the strip.
    linkedin = fake_content() | fake_projects()
    linkedin.pop("work")
    assert problems(linkedin) == []
    # A media slot with a recorded clip.
    clip = fake_content() | fake_projects()
    clip["project_sections"][0]["media"] = {
        "video": "/static/demo/fake.mp4", "poster": "/static/demo/fake.jpg",
    }  # fmt: skip
    assert problems(clip) == []


def test_projects_refuse_unknown_and_missing_keys():
    unknown = fake_content() | fake_projects()
    unknown["projects"][0]["stars"] = 5
    found = problems(unknown)
    assert len(found) == 1 and found[0].startswith("projects/0:")

    no_line = fake_content() | fake_projects()
    del no_line["projects"][1]["line"]
    assert problems(no_line)

    bad_media = fake_content() | fake_projects()
    bad_media["project_sections"][0]["media"]["autoplay"] = True
    assert problems(bad_media)

    no_parts = fake_content() | fake_projects()
    del no_parts["project_sections"][0]["parts"]
    assert problems(no_parts)


def test_a_project_section_may_carry_a_demo_link_a_theme_and_an_orb_mark():
    """Kevin, 2026-11-22: a live demo link, a palette per section, and the orb's mark."""
    content = fake_content() | fake_projects()
    content["project_sections"][0].update(
        link={"href": "https://demo.example.test", "label": "Try the live demo"},
        theme="ledger",
        orb_mark="q",
    )
    assert problems(content) == []


def test_a_project_section_may_hold_the_store_rep_with_its_mood_and_mark():
    """Kevin, 2026-11-22: the store rep as a section of its own, the orb turning into its mark."""
    content = fake_content() | fake_projects()
    content["project_sections"][0].update(widget="store_rep", theme="shop", orb_mark="larkspur")
    assert problems(content) == []
    for key, bad in (("widget", "chat"), ("theme", "forest"), ("orb_mark", "logo")):
        broken = fake_content() | fake_projects()
        broken["project_sections"][0][key] = bad
        found = problems(broken)
        assert found and found[0].startswith(f"project_sections/0/{key}"), (key, found)


def test_a_project_section_may_lead_with_its_video_and_move_its_diagram():
    """Kevin, 2026-12-22: Otto takes LEGION's place, so its section can do what LEGION's did."""
    content = fake_content() | fake_projects()
    section = content["project_sections"][0]
    section.update(nav="Fake", theme="otto")
    section["media"] = {"lead": True, "video": "fake.mp4", "poster": "fake.jpg"}
    section["parts"][0].update(lights=["Fake engine"], short="Fewer fake words.")
    assert problems(content) == []
    for where, key, bad in (
        (section, "nav", 3),
        (section["media"], "lead", "yes"),
        (section["parts"][0], "lights", "Fake engine"),
        (section["parts"][0], "short", "x" * 161),
    ):
        good = where[key]
        where[key] = bad
        assert problems(content), key
        where[key] = good


def test_a_legion_part_may_name_the_diagram_boxes_it_lights():
    """Kevin, 2026-11-22: the words move with the diagram's highlights."""
    content = fake_content() | fake_projects()
    content["legion"]["parts"][0]["lights"] = ["Fake engine", "Fake phone"]
    assert problems(content) == []
    content["legion"]["parts"][0]["lights"] = "Fake engine"
    assert problems(content)
    # An empty name would light every box with no heading; a name past 80 characters is no
    # heading; more than a dozen is no step.
    for bad in ([""], ["   "], ["x" * 81], ["Fake"] * 13):
        content["legion"]["parts"][0]["lights"] = bad
        assert problems(content), bad
    content["legion"]["parts"][0]["lights"] = ["ok"]
    content["legion"]["parts"][0]["glow"] = True
    assert problems(content)


def test_a_legion_part_may_carry_a_shorter_phone_wording():
    """Blind review D2: the same words, fewer of them, for a phone's small card."""
    content = fake_content() | fake_projects()
    content["legion"]["parts"][0]["short"] = "Fewer fake words."
    assert problems(content) == []
    for bad in ("", "   ", "x" * 161, 3):
        content["legion"]["parts"][0]["short"] = bad
        assert problems(content), bad


def test_the_legion_section_may_carry_a_quality_block_and_refuses_a_bad_one():
    """Kevin, 2026-11-22: "quality for voice agents" inside the LEGION section."""
    content = fake_content() | fake_projects()
    content["legion"]["quality"] = {
        "title": "Quality for voice agents",
        "stats": [{"value": "12", "label": "lorem cases"}],
        "checks": [{"title": "Lorem", "body": "Ipsum."}],
    }
    assert problems(content) == []
    content["legion"]["quality"]["stats"] = [{"value": "1", "label": "x"}] * 7
    assert problems(content)
    content["legion"]["quality"] = {"title": "Q", "stats": [], "checks": [], "extra": 1}
    assert problems(content)


@pytest.mark.parametrize(
    ("key", "value"),
    [
        ("link", {"href": "http://demo.example.test", "label": "Try it"}),
        ("link", {"href": "javascript:alert(1)", "label": "Try it"}),
        ("link", {"href": "https://demo.example.test"}),
        ("link", {"href": "https://demo.example.test", "label": "x", "target": "_top"}),
        ("theme", "neon"),
        ("orb_mark", "logo"),
    ],
)
def test_a_project_section_refuses_a_bad_link_theme_or_mark(key, value):
    content = fake_content() | fake_projects()
    content["project_sections"][0][key] = value
    found = problems(content)
    assert found and found[0].startswith(f"project_sections/0/{key}")


@pytest.mark.parametrize("bad_id", ["legion", "work", "Fake Two", "1fake", "", "x" * 41])
def test_a_project_section_id_is_a_safe_anchor_the_page_does_not_already_use(bad_id):
    content = fake_content() | fake_projects()
    content["project_sections"][0]["id"] = bad_id
    content["projects"][1].pop("href")
    found = problems(content)
    assert found and found[0].startswith("project_sections/0/id:")


def test_a_strip_anchor_must_name_a_section_on_the_page_and_ids_are_unique():
    dead = fake_content() | fake_projects()
    dead["projects"][1]["href"] = "#nowhere"
    assert problems(dead) == [
        "projects/1/href: '#nowhere' names no section on this page "
        "(there are: experience, fake-two, legion, work)"
    ]
    # `#legion` with no legion section is a dead link too.
    no_legion = fake_content() | fake_projects()
    no_legion.pop("legion")
    assert problems(no_legion)[0].startswith("projects/0/href:")
    # A link out is not checked.
    out = fake_content() | fake_projects()
    out["projects"][2]["href"] = "https://example.com/fake"
    assert problems(out) == []

    twice = fake_content() | fake_projects()
    twice["project_sections"].append(dict(twice["project_sections"][0]))
    assert problems(twice) == ["project_sections/1/id: 'fake-two' is used twice"]


def test_projects_are_served_and_load_through_the_command(recruiter, tmp_path):
    content = fake_content() | fake_projects()
    load_fake(tmp_path, content=content)
    served = recruiter.get("/api/demo/content").json()
    assert served["projects"] == fake_projects()["projects"]
    assert served["project_sections"] == fake_projects()["project_sections"]
    assert "profile" not in served


def test_a_bad_project_strip_loads_nothing(tmp_path):
    content = fake_content() | fake_projects()
    content["projects"][0]["href"] = "#nowhere"
    with pytest.raises(CommandError, match="projects/0/href"):
        load_fake(tmp_path, content=content)
    assert RecruiterContent.objects.count() == 0


# =============================================================================
# The LinkedIn version (Kevin, 2026-11-04: "a stripped of work-section version for
# linkedin"; the resume code keeps the full page)
# =============================================================================


def _linkedin_version() -> dict:
    content = fake_content()
    content.pop("work")
    content["profile"] = {"Experience": "Stripped experience line."}
    return content


def _load_linkedin(tmp_path):
    folder = write_folder(tmp_path / "li", _linkedin_version(), report=False, resume=False)
    out = StringIO()
    call_command("load_recruiter_content", str(folder), "--for-code", "LinkedIn", stdout=out)
    return out.getvalue()


def _enter(code) -> APIClient:
    browser = APIClient()
    assert browser.post("/api/demo/enter", {"code": code}, format="json").status_code == 201
    return browser


def test_a_labelled_code_reads_its_own_version_and_the_resume_code_the_full(db, tmp_path):
    Household.objects.create(name="Demo")
    _r, resume_code = DemoCode.rotate()
    _l, linkedin_code = DemoCode.rotate(label="linkedin", daily_cap_cents=200)
    load_fake(tmp_path)
    assert "(linkedin)" in _load_linkedin(tmp_path)

    full = _enter(resume_code).get("/api/demo/content")
    assert full.data["work"] == fake_content()["work"]
    assert full.data["assets"]["resume"] is not None

    stranger = _enter(linkedin_code)
    page = stranger.get("/api/demo/content")
    assert page.status_code == 200
    assert "work" not in page.data
    assert page.data["assets"] == {"report": None, "resume": None, "resume_image": None}
    assert stranger.get("/api/demo/asset/resume").status_code == 404
    assert stranger.get("/api/demo/asset/report").status_code == 404
    about = _tool(stranger, "about_kevin").data["text"]
    assert "Stripped experience line." in about
    assert "three years of pretend work" not in about


def test_a_labelled_code_with_no_version_of_its_own_reads_the_full_one(db, tmp_path):
    Household.objects.create(name="Demo")
    _l, code = DemoCode.rotate(label="linkedin")
    load_fake(tmp_path)
    assert _enter(code).get("/api/demo/content").data["work"] == fake_content()["work"]


def test_an_owner_previews_the_full_version(token_a, tmp_path):
    load_fake(tmp_path)
    _load_linkedin(tmp_path)
    assert token_a.get("/api/demo/content").data["work"] == fake_content()["work"]
