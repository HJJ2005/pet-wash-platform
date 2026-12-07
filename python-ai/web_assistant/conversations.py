import asyncio
import hashlib
from collections import OrderedDict
from dataclasses import dataclass, field
from time import monotonic
from uuid import UUID

from gateway import BookingReceipt, CatalogItem

from .schemas import BookingPreview


@dataclass
class Conversation:
    touched_at: float = field(default_factory=monotonic)
    lock: asyncio.Lock = field(default_factory=asyncio.Lock)
    services: list[CatalogItem] = field(default_factory=list)
    selection: CatalogItem | None = None
    service_type: int | None = None
    appointment_time: str | None = None
    preparing: bool = False
    preview: BookingPreview | None = None
    receipt: BookingReceipt | None = None

    def reset_booking(self) -> None:
        self.selection = None
        self.service_type = None
        self.appointment_time = None
        self.preparing = False
        self.preview = None
        self.receipt = None


class ConversationStore:
    ttl = 30 * 60
    limit = 512

    def __init__(self):
        self.sessions: OrderedDict[tuple[str, UUID], Conversation] = OrderedDict()

    def get(self, token: str | None, conversation_id: UUID, *, create: bool = True) -> Conversation | None:
        # 会话同时按登录凭证和会话 ID 隔离。只保留 Token 的摘要和公开套餐信息。
        now = monotonic()
        owner = hashlib.sha256(token.encode()).hexdigest() if token else "anonymous"
        key = (owner, conversation_id)
        for session_key, session in list(self.sessions.items()):
            if now - session.touched_at >= self.ttl and not session.lock.locked():
                del self.sessions[session_key]
        session = self.sessions.get(key)
        if session is None and create:
            if len(self.sessions) >= self.limit:
                for session_key, candidate in self.sessions.items():
                    if not candidate.lock.locked():
                        del self.sessions[session_key]
                        break
                else:
                    return None
            session = self.sessions[key] = Conversation()
        if session is not None:
            session.touched_at = now
            self.sessions.move_to_end(key)
        return session
