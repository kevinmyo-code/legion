"""`GET /api/lab` (LAB-517 T2): the member's lab, built by `board.lab`, DARK with the board.

The phone's `claude_session` `where` and its Lab screen read this; `lab_status` is the same
builder for an engine turn. Device token or browser session; 404 before anything while
`LEGION_BOARD` is off, 403 for a recruiter (`board.idea_views._MemberIdeaView`).
"""

from __future__ import annotations

from drf_spectacular.utils import extend_schema
from rest_framework import serializers
from rest_framework.response import Response

from api.schema import DetailSerializer
from board import lab
from board.idea_views import OFF, _MemberIdeaView
from board.views import TAGS
from engine_mcp import cards


class LabSerializer(serializers.Serializer):
    card = serializers.JSONField(
        allow_null=True,
        help_text=(
            "The Lab card (`engine_mcp.cards.lab_card`): `at`, `board`, `note`, `projects`, "
            "`places`, `github`. Null when the card could not be built."
        ),
    )
    spoken = serializers.ListField(
        child=serializers.CharField(),
        help_text="Said word for word, by code; card titles and session names may be in them.",
    )
    for_model = serializers.CharField(
        help_text="Freshness, counts and GitHub counts only: what a model beside the voice reads."
    )


class LabView(_MemberIdeaView):
    @extend_schema(
        operation_id="api_lab",
        tags=TAGS,
        responses={200: LabSerializer, 403: DetailSerializer, 404: OFF},
    )
    def get(self, request):
        out = lab.build(request)
        return Response(
            {
                "card": cards.safe(cards.lab_card, out["lab"]),
                "spoken": out["spoken"],
                "for_model": out["for_model"],
            }
        )
