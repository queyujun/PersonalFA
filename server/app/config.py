from __future__ import annotations

from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """Env-driven service configuration.

    All env vars use the CAPEX_ prefix; secrets live only in .env / process env.
    """

    model_config = SettingsConfigDict(
        env_file=".env",
        env_prefix="CAPEX_",
        case_sensitive=False,
        extra="ignore",
    )

    app_name: str = "pfa-capex-service"
    environment: str = "dev"
    data_dir: Path = Path("./data")
    database_path: str | None = None
    app_token_sha256: str = ""
    admin_token_sha256: str = ""
    deepseek_api_key: str = ""
    tavily_api_key: str = ""
    # Web search backend: "ddg" (no signup, no card) or "tavily" (needs an API key).
    search_backend: str = "ddg"
    source_user_agent: str = "PFA-Capex/0.1 (personal research)"
    timezone: str = "Asia/Shanghai"
    daily_hour: int = 7
    daily_minute: int = 0
    http_timeout_seconds: float = 20.0
    tavily_daily_cap: int = 15
    tavily_monthly_cap: int = 450
    app_rate_per_minute: int = 60
    app_rate_per_day: int = 1000

    @property
    def db_path(self) -> Path:
        if self.database_path:
            return Path(self.database_path)
        return self.data_dir / "capex.db"

    @property
    def backups_dir(self) -> Path:
        return self.data_dir / "backups"

    def prepare_dirs(self) -> None:
        self.data_dir.mkdir(parents=True, exist_ok=True)
        self.backups_dir.mkdir(parents=True, exist_ok=True)

    @property
    def has_app_token(self) -> bool:
        return bool(self.app_token_sha256.strip())

    @property
    def has_admin_token(self) -> bool:
        return bool(self.admin_token_sha256.strip())

    @property
    def has_search(self) -> bool:
        """当前后端是否可用：DDG 无需任何凭据，Tavily 需要 key。"""
        backend = self.search_backend.strip().lower()
        if backend == "tavily":
            return bool(self.tavily_api_key.strip())
        return backend == "ddg"
