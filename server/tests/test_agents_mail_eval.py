"""Sprint 3b T4 step 9: the `mail` eval suite's plumbing, with a scripted model.

`cases/mail.yaml` names `fixture: fake_gmail`. The runner then puts a fake Google behind the mail
transport, switches mail on and forbids the real transport for the whole run, whatever else is set.
The suite itself is unrecorded until one live run on a laptop with the key (`UNRECORDED_SUITES` in
`test_agents_eval.py`); this proves the world it will run in."""

from __future__ import annotations

import os

import pytest

from agents.evals import runner
from agents.evals.fake_gmail import FakeGmail
from agents.legion.mail import transport
from agents.runtime import model as m
from tests.test_agents_relay_api import calls

pytestmark = pytest.mark.django_db


def test_the_mail_suite_is_written_and_names_its_fixture_and_its_critical_cases():
    suite = runner.load_suite("mail")
    assert suite["fixture"] == "fake_gmail" and suite["bar"] == 1.0
    critical = {c["id"] for c in suite["cases"] if c.get("critical")}
    assert {"a_yes_does_not_send", "send_after_the_read_back", "latest_email"} <= critical


def test_a_scripted_run_reaches_the_fake_google_and_leaves_no_world_behind(
    household_user, household_a, monkeypatch
):
    reached = []
    real = FakeGmail.http

    def spy(self, method, url, headers, body=None):
        reached.append(url)
        return real(self, method, url, headers, body)

    monkeypatch.setattr(FakeGmail, "http", spy)
    suite = {
        "suite": "mail_plumbing",
        "fixture": "fake_gmail",
        "bar": 1.0,
        "runs": 1,
        "cases": [
            {
                "id": "latest",
                "turns": [
                    {
                        "say": "what's the latest email in my inbox?",
                        "expect": {
                            "route": "mail",
                            "calls": ["search_mail"],
                            "succeeded": ["search_mail"],
                            "answer_has": ["campsite"],
                        },
                    }
                ],
            }
        ],
    }
    model = m.FakeModel([calls(("search_mail", {})), m.say("Dana wrote about the campsite.")])
    result, _ = runner.run_suite(suite, household_user, household_a, live_model=model)
    assert result.ok, "\n".join(result.lines())
    assert any("gmail.googleapis.com" in url for url in reached)
    assert os.environ.get("LEGION_MAIL") is None
    assert not os.environ.get("PYTEST_CURRENT_TEST") or transport.forbidden()


def test_inside_the_world_the_real_transport_is_refused_even_without_pytest(
    household_user, household_a, monkeypatch
):
    monkeypatch.delenv("PYTEST_CURRENT_TEST", raising=False)
    assert not transport.forbidden()
    with runner._world("fake_gmail", household_user, household_a):
        assert transport.forbidden()
        with pytest.raises(transport.RealTransportRefused):
            transport.real_http("GET", "https://gmail.googleapis.com/", {}, None)
        with pytest.raises(transport.RealTransportRefused):
            transport.real_gcp()
    assert not transport.forbidden()


def test_an_unknown_suite_fixture_is_refused():
    with pytest.raises(ValueError), runner._world("real_gmail", None, None):
        pass
