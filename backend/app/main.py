from __future__ import annotations

import asyncio
import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI

from app.agy_store import AgyLocalStore
from app.config import Settings
from app.db import Database
from app.routes import router
from app.run_manager import RunManager

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s [%(name)s] %(message)s",
)
logger = logging.getLogger("agy_mobile")


def create_app(settings: Settings | None = None) -> FastAPI:
    resolved_settings = settings or Settings.from_env()
    db = Database(resolved_settings.db_path)
    agy_store = AgyLocalStore(resolved_settings)
    run_manager = RunManager(resolved_settings, db, agy_store)

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        await db.init()
        orphaned = await db.recover_orphaned_runs()
        if orphaned:
            logger.warning("Recovered %d orphaned running task(s) from previous crash/restart", orphaned)
        logger.info(
            "AGY Pocket Backend v0.5 ready (host=%s port=%d agy_bin=%s mode=%s workdir=%s)",
            resolved_settings.host,
            resolved_settings.port,
            resolved_settings.agy_bin,
            resolved_settings.agy_mode or "default",
            resolved_settings.agy_workdir,
        )
        warmup_task = asyncio.create_task(agy_store.warmup(), name="agy-meta-warmup")
        try:
            yield
        finally:
            warmup_task.cancel()
            try:
                await warmup_task
            except asyncio.CancelledError:
                pass
            await run_manager.shutdown()
            await db.close()

    app = FastAPI(title="AGY Pocket Backend", version="0.5.0", lifespan=lifespan)
    app.state.settings = resolved_settings
    app.state.db = db
    app.state.run_manager = run_manager
    app.state.agy_store = agy_store
    app.include_router(router)
    return app


def get_app() -> FastAPI:
    return create_app()
