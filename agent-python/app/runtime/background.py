"""Background worker, scheduler and RabbitMQ consumer lifecycle."""
from __future__ import annotations

import asyncio
from typing import Any

from app.runtime.events import RabbitMQEventConsumerThread, RuntimeEventConsumer
from app.runtime.scheduler import RuntimeScheduler
from app.runtime.worker import RuntimeWorker


class BackgroundRuntime:
    def __init__(
        self,
        *,
        settings: Any,
        session_factory: Any,
        registry: Any,
        java_client: Any,
        model_gateway: Any,
        knowledge_service: Any = None,
        skill_resolver: Any = None,
        intent_recognizer: Any = None,
    ) -> None:
        self.settings = settings
        self.session_factory = session_factory
        self.registry = registry
        self.java_client = java_client
        self.model_gateway = model_gateway
        self.knowledge_service = knowledge_service
        self.skill_resolver = skill_resolver
        self.intent_recognizer = intent_recognizer
        self._stop = asyncio.Event()
        self._tasks: list[asyncio.Task[Any]] = []
        self._consumer: RabbitMQEventConsumerThread | None = None
        self.worker: RuntimeWorker | None = None
        self.workers: list[RuntimeWorker] = []
        self.scheduler: RuntimeScheduler | None = None
        self.event_consumer: RuntimeEventConsumer | None = None

    async def start(self) -> None:
        self._stop = asyncio.Event()
        if getattr(self.settings, "agent_worker_enabled", True):
            concurrency = max(1, int(getattr(self.settings, "agent_worker_concurrency", 4)))
            self.workers = []
            for idx in range(concurrency):
                worker = RuntimeWorker(
                    settings=self.settings,
                    session_factory=self.session_factory,
                    registry=self.registry,
                    java_client=self.java_client,
                    model_gateway=self.model_gateway,
                    knowledge_service=self.knowledge_service,
                    skill_resolver=self.skill_resolver,
                    intent_recognizer=self.intent_recognizer,
                    worker_id=f"worker-pool-{idx + 1}",
                )
                self.workers.append(worker)
                self._tasks.append(
                    asyncio.create_task(
                        self._worker_loop(worker),
                        name=f"shopops-agent-worker-{idx + 1}",
                    )
                )
            self.worker = self.workers[0]
        if getattr(self.settings, "agent_scheduler_enabled", True):
            self.scheduler = RuntimeScheduler(
                settings=self.settings,
                session_factory=self.session_factory,
            )
            self._tasks.append(asyncio.create_task(self._scheduler_loop(), name="shopops-agent-scheduler"))
        if getattr(self.settings, "agent_consumer_enabled", True):
            self.event_consumer = RuntimeEventConsumer(session_factory=self.session_factory)
            rabbit_secret = self.settings.rabbitmq_url
            rabbit_url = (
                rabbit_secret.get_secret_value() if hasattr(rabbit_secret, "get_secret_value") else str(rabbit_secret)
            )
            self._consumer = RabbitMQEventConsumerThread(
                rabbitmq_url=rabbit_url,
                handler=self.event_consumer,
                reconnect_seconds=float(getattr(self.settings, "agent_consumer_reconnect_seconds", 2.0)),
            )
            self._consumer.start()

    async def _worker_loop(self, worker: RuntimeWorker | None = None) -> None:
        target = worker or self.worker
        assert target is not None
        interval = float(getattr(self.settings, "agent_worker_poll_interval_seconds", 0.5))
        while not self._stop.is_set():
            processed = None
            try:
                processed = await target.run_once()
            except asyncio.CancelledError:
                raise
            except Exception:
                await asyncio.sleep(interval)
                continue
            if processed is None:
                try:
                    await asyncio.wait_for(self._stop.wait(), timeout=interval)
                except asyncio.TimeoutError:
                    pass

    async def _scheduler_loop(self) -> None:
        assert self.scheduler is not None
        interval = max(1.0, float(getattr(self.settings, "agent_worker_poll_interval_seconds", 0.5)))
        while not self._stop.is_set():
            try:
                await asyncio.to_thread(self.scheduler.run_once)
            except asyncio.CancelledError:
                raise
            except Exception:
                pass
            try:
                await asyncio.wait_for(self._stop.wait(), timeout=interval)
            except asyncio.TimeoutError:
                pass

    async def stop(self) -> None:
        self._stop.set()
        for task in self._tasks:
            task.cancel()
        for task in self._tasks:
            try:
                await task
            except (asyncio.CancelledError, Exception):
                pass
        self._tasks.clear()
        if self._consumer is not None:
            await asyncio.to_thread(self._consumer.stop)
            self._consumer = None
