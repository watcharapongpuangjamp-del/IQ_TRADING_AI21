from functools import lru_cache
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    app_name: str = "IQ Trading AI Backend"
    app_env: str = "development"
    database_url: str = "sqlite:///./iq_trading.db"
    default_execution_mode: str = "SIMULATION"
    allow_live_trading: bool = False
    api_bearer_token: str = ""
    allowed_origins: str = ""
    model_artifacts_dir: str = "artifacts/models"
    hybrid_paper_database_path: str = "./data/hybrid_paper_trades.sqlite3"
    broker_adapter: str = "simulation"
    broker_base_url: str = ""
    broker_api_token: str = ""
    broker_timeout_seconds: float = 10.0
    iqair_api_key: str = ""
    iqoption_email: str = ""
    iqoption_password: str = ""
    iqoption_balance_mode: str = "PRACTICE"


@lru_cache
def get_settings() -> Settings:
    return Settings()
