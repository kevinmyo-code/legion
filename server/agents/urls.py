from django.urls import path

from agents.conversation_views import AgentConversationCloseView
from agents.mail_views import (
    MailCallbackView,
    MailConnectView,
    MailDisconnectView,
    MailStatusView,
)
from agents.relay_views import (
    AgentToolResultView,
    AgentTurnGoView,
    AgentTurnStatusView,
    AgentTurnTakeView,
)
from agents.views import (
    AgentBrainView,
    AgentCancelView,
    AgentLimbView,
    AgentProbeSseView,
    AgentTurnStreamView,
    AgentTurnView,
    AgentWarmView,
)

urlpatterns = [
    path("turn", AgentTurnView.as_view(), name="agents-turn"),
    path("turn/stream", AgentTurnStreamView.as_view(), name="agents-turn-stream"),
    path("turn/<uuid:turn_id>", AgentTurnStatusView.as_view(), name="agents-turn-status"),
    path("turn/<uuid:turn_id>/go", AgentTurnGoView.as_view(), name="agents-turn-go"),
    path("turn/<uuid:turn_id>/take", AgentTurnTakeView.as_view(), name="agents-turn-take"),
    path("turn/<uuid:turn_id>/cancel", AgentCancelView.as_view(), name="agents-turn-cancel"),
    path(
        "turn/<uuid:turn_id>/tool_result",
        AgentToolResultView.as_view(),
        name="agents-turn-tool-result",
    ),
    path(
        "conversation/<uuid:conversation_id>/close",
        AgentConversationCloseView.as_view(),
        name="agents-conversation-close",
    ),
    path("limb", AgentLimbView.as_view(), name="agents-limb"),
    path("brain", AgentBrainView.as_view(), name="agents-brain"),
    path("warm", AgentWarmView.as_view(), name="agents-warm"),
    path("probe/sse", AgentProbeSseView.as_view(), name="agents-probe-sse"),
    # Connecting a member's Gmail (ADR 0099): the web Settings page's four routes.
    path("google/mail/connect", MailConnectView.as_view(), name="agents-google-mail-connect"),
    path(
        "google/mail/callback", MailCallbackView.as_view(), name="agents-google-mail-callback"
    ),
    path("google/mail/status", MailStatusView.as_view(), name="agents-google-mail-status"),
    path(
        "google/mail/disconnect",
        MailDisconnectView.as_view(),
        name="agents-google-mail-disconnect",
    ),
]
