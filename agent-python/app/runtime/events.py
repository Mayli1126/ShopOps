"""ShopOps event envelope validation, idempotent wait wakeup and RabbitMQ consumer."""
from __future__ import annotations

import json
import logging
import threading
from datetime import datetime
from typing import Any
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, ValidationError
from sqlalchemy import select
from sqlalchemy.orm import Session, sessionmaker

from app.models.entities import AgentRunEvent, AgentRunWait
from app.runtime.state_machine import WAITING_STATES, is_terminal
from app.runtime.time_utils import to_db_utc, utc_now
from app.runtime.transitions import latest_state, lock_run, transition_run

logger = logging.getLogger("shopops.events")

EVENT_QUEUE = "shopops.agent.events"
EVENT_EXCHANGE = "shopops.events"
APPROVAL_EVENT_TYPES = frozenset(
    {"approval.decided", "approval.executed", "approval.execution_failed", "approval.expired"}
)


class ShopOpsEventEnvelope(BaseModel):
    model_config = ConfigDict(extra="forbid")

    event_id: UUID
    event_type: str = Field(min_length=1, max_length=128)
    occurred_at: datetime
    trace_id: str
    store_id: UUID
    aggregate_type: str
    aggregate_id: UUID
    aggregate_version: int = Field(ge=0)
    payload: dict[str, Any]


def _correlation_candidates(envelope: ShopOpsEventEnvelope) -> set[str]:
    candidates = {str(envelope.aggregate_id)}
    for key, value in envelope.payload.items():
        if (key == "id" or key.endswith("_id")) and isinstance(value, (str, int)):
            candidates.add(str(value))
    return candidates


def _wait_matches(wait: AgentRunWait, envelope: ShopOpsEventEnvelope, candidates: set[str]) -> bool:
    if envelope.event_type in APPROVAL_EVENT_TYPES or envelope.event_type.startswith("approval."):
        if wait.wait_type in {"APPROVAL", "CONFIRMATION"}:
            approval_id = envelope.payload.get("approval_id")
            if approval_id is None or wait.correlation_key != str(approval_id):
                return False
            if envelope.event_type == "approval.decided":
                decision = str(envelope.payload.get("status") or "").upper()
                # APPROVED only records the decision; wait for approval.executed /
                # approval.execution_failed / approval.expired so we never race
                # ahead of Java's execution transaction.
                if decision == "APPROVED":
                    return False
            return True
    return wait.event_type == envelope.event_type and wait.correlation_key in candidates


class RuntimeEventConsumer:
    """Processes durable ShopOps event envelopes; DB waits are authoritative."""

    def __init__(self, *, session_factory: sessionmaker[Session]) -> None:
        self.session_factory = session_factory

    def handle_envelope(self, raw: ShopOpsEventEnvelope | dict[str, Any]) -> bool:
        try:
            envelope = raw if isinstance(raw, ShopOpsEventEnvelope) else ShopOpsEventEnvelope.model_validate(raw)
        except ValidationError:
            log_event_warning("event.envelope_invalid", "invalid event envelope ignored")
            return False
        event_id = str(envelope.event_id)
        with self.session_factory() as session:
            session.begin()
            duplicate = session.execute(
                select(AgentRunEvent.id)
                .where(
                    AgentRunEvent.payload_json["wakeup_event_id"].as_string() == event_id,
                )
                .limit(1)
            ).scalar_one_or_none()
            if duplicate is not None:
                session.rollback()
                return False

            waits = session.execute(
                select(AgentRunWait)
                .where(AgentRunWait.status == "WAITING")
                .with_for_update(skip_locked=True)
            ).scalars().all()
            candidates = _correlation_candidates(envelope)
            now = utc_now()
            applied = False
            for wait in waits:
                if not _wait_matches(wait, envelope, candidates):
                    continue
                if wait.expires_at is not None and wait.expires_at <= now:
                    wait.status = "EXPIRED"
                    wait.updated_at = now
                    continue
                run = lock_run(session, wait.run_id)
                if run is None or is_terminal(run.status) or run.status not in WAITING_STATES:
                    wait.status = "CANCELLED"
                    wait.updated_at = now
                    continue
                wait.status = "RESOLVED"
                wait.resolved_at = now
                wait.updated_at = now
                state = latest_state(session, run.id)
                state["resume_event"] = {
                    "event_id": event_id,
                    "event_type": envelope.event_type,
                    "aggregate_id": str(envelope.aggregate_id),
                    "trace_id": envelope.trace_id,
                    "payload": envelope.payload,
                    "source": "rabbitmq",
                }
                pending = state.get("pending_approval")
                if isinstance(pending, dict) and pending:
                    state["waiting_tool_call"] = pending
                    state["pending_approval"] = None
                state["pending_wait"] = None
                transition_run(
                    session,
                    run,
                    "RESUMING",
                    payload={
                        "trigger": "business_event",
                        "wait_id": wait.id,
                        "wakeup_event_id": event_id,
                        "wakeup_event_type": envelope.event_type,
                    },
                    node="resuming",
                    state=state,
                    clear_lease=True,
                )
                applied = True
            if applied:
                session.commit()
                log_event_info(
                    "event.wakeup_applied",
                    "waiting run resumed by event",
                    event_type=envelope.event_type,
                    event_id=event_id,
                )
                return True
            session.commit()
            return False


def log_event_warning(event: str, message: str, **fields: Any) -> None:
    from app.observability.logging import log_event

    log_event(logger, logging.WARNING, event, message, **fields)


def log_event_info(event: str, message: str, **fields: Any) -> None:
    from app.observability.logging import log_event

    log_event(logger, logging.INFO, event, message, **fields)


class RabbitMQEventConsumerThread:
    """Background durable queue consumer; connection failures degrade/reconnect, never crash startup."""

    def __init__(
        self,
        *,
        rabbitmq_url: str,
        handler: RuntimeEventConsumer,
        reconnect_seconds: float = 2.0,
        queue_name: str = EVENT_QUEUE,
        exchange_name: str = EVENT_EXCHANGE,
    ) -> None:
        self._rabbitmq_url = rabbitmq_url
        self.handler = handler
        self.reconnect_seconds = reconnect_seconds
        self.queue_name = queue_name
        self.exchange_name = exchange_name
        self._stop = threading.Event()
        self.connected = threading.Event()
        self._thread: threading.Thread | None = None
        self._connection: Any = None

    def start(self) -> None:
        if self._thread is not None and self._thread.is_alive():
            return
        self._stop.clear()
        self._thread = threading.Thread(target=self._run, name="shopops-agent-events", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        self.connected.clear()
        if self._thread is not None:
            # Let the consumer thread close its own pika connection cleanly.
            self._thread.join(timeout=3.0)
            if self._thread.is_alive():
                connection = self._connection
                if connection is not None:
                    try:
                        if connection.is_open:
                            connection.close()
                    except Exception:
                        pass
                self._thread.join(timeout=1.0)
            self._thread = None

    def _declare(self, channel: Any) -> None:
        channel.exchange_declare(
            exchange=self.exchange_name,
            exchange_type="topic",
            durable=True,
            auto_delete=False,
        )
        channel.queue_declare(queue=self.queue_name, durable=True, auto_delete=False)
        channel.queue_bind(queue=self.queue_name, exchange=self.exchange_name, routing_key="#")

    def _on_message(self, channel: Any, method: Any, properties: Any, body: bytes) -> None:
        try:
            payload = json.loads(body.decode("utf-8"))
        except Exception:
            log_event_warning("event.payload_invalid", "malformed event payload dropped")
            channel.basic_ack(delivery_tag=method.delivery_tag)
            return
        try:
            self.handler.handle_envelope(payload)
        except Exception as exc:
            log_event_warning(
                "event.handling_failed",
                "event handling failed; requeueing",
                error_type=type(exc).__name__,
            )
            channel.basic_nack(delivery_tag=method.delivery_tag, requeue=True)
            return
        channel.basic_ack(delivery_tag=method.delivery_tag)

    def _run(self) -> None:
        try:
            import pika
        except Exception:
            log_event_warning("event.consumer_unavailable", "rabbitmq client library unavailable")
            return
        while not self._stop.is_set():
            connection = None
            try:
                parameters = pika.URLParameters(self._rabbitmq_url)
                parameters.blocked_connection_timeout = 5
                parameters.socket_timeout = 5
                parameters.heartbeat = 30
                connection = pika.BlockingConnection(parameters)
                self._connection = connection
                channel = connection.channel()
                channel.basic_qos(prefetch_count=10)
                self._declare(channel)
                channel.basic_consume(
                    queue=self.queue_name,
                    on_message_callback=self._on_message,
                    auto_ack=False,
                )
                log_event_info("event.consumer_started", "rabbitmq event consumer connected", queue=self.queue_name)
                self.connected.set()
                while not self._stop.is_set() and connection.is_open:
                    connection.process_data_events(time_limit=0.5)
            except Exception as exc:
                log_event_warning(
                    "event.consumer_disconnected",
                    "rabbitmq consumer unavailable; backing off",
                    error_type=type(exc).__name__,
                )
            finally:
                self.connected.clear()
                self._connection = None
                if connection is not None:
                    try:
                        if connection.is_open:
                            connection.close()
                    except Exception:
                        pass
            if not self._stop.is_set():
                self._stop.wait(self.reconnect_seconds)


__all__ = [
    "EVENT_EXCHANGE",
    "EVENT_QUEUE",
    "RabbitMQEventConsumerThread",
    "RuntimeEventConsumer",
    "ShopOpsEventEnvelope",
]
