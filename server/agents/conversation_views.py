"""`POST /api/agents/conversation/<id>/close` (voice wire v1 section 5, sprint 3b T5 PR3 fix
round 1): the phone says a conversation is over. DARK like every agents route.

Today this does one thing: a TEST conversation (`client_facts.test_mode`) has every word it left on
the engine scrubbed (`agents/legion/test_scrub.py`). The contract's other half of a close, writing
down the facts owed (`played`, `cut_off`), is not built: the body is accepted and ignored. A close
of any other conversation, of one already scrubbed, or of one that is not the member's own is a
quiet 204: a close never tells a caller which ids exist. Idempotent.
"""

from __future__ import annotations

from drf_spectacular.utils import OpenApiResponse, extend_schema
from rest_framework import status
from rest_framework.response import Response

from agents import views
from agents.legion import test_scrub
from agents.legion.turn import existing_conversation
from api.schema import DetailSerializer
from headunit_signin.authentication import HeadUnitTokenAuthentication


class AgentConversationCloseView(views._SwitchedAgentsView):
    # The phone's door only: a head unit has no test conversation and is not on its token scope's
    # route list (`headunit_signin.scope.ROUTES`), so its token is not accepted here.
    authentication_classes = [
        cls
        for cls in views.AgentTurnView.authentication_classes
        if cls is not HeadUnitTokenAuthentication
    ]

    @extend_schema(
        tags=views.AGENTS_TAGS,
        operation_id="api_agents_conversation_close",
        summary="Close the member's own conversation; a test conversation's words are scrubbed",
        request=None,
        responses={
            204: OpenApiResponse(description="Closed (or nothing to do)."),
            404: OpenApiResponse(DetailSerializer, description="The agent turn is switched off."),
        },
    )
    def post(self, request, conversation_id):
        found = existing_conversation(request, conversation_id)
        if found is not None and found.test_mode:
            test_scrub.scrub(found.pk)
        return Response(status=status.HTTP_204_NO_CONTENT)
