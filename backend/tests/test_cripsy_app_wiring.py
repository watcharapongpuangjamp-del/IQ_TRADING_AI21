import unittest

from app.config import Settings
from app.connectors.cripsy_native import CripsyPracticeConnector
from app.main import create_app


class CripsyAppWiringTests(unittest.TestCase):
    def test_cripsy_adapter_selects_native_practice_connector(self):
        settings = Settings(
            broker_adapter="cripsy",
            iqoption_email="practice@example.com",
            iqoption_password="practice-password",
            allow_live_trading=False,
            database_url="sqlite:///./test_cripsy_wiring.db",
        )
        app = create_app(custom_settings=settings)

        self.assertIsInstance(app.state.connector, CripsyPracticeConnector)
        self.assertFalse(app.state.connector.live_authorized)
        self.assertFalse(settings.allow_live_trading)
        self.assertFalse(app.state.connector.connected)

    def test_unknown_adapter_still_defaults_to_simulation(self):
        settings = Settings(broker_adapter="unknown-adapter", allow_live_trading=False)
        app = create_app(custom_settings=settings)

        self.assertEqual(app.state.connector.name, "Local Simulation Engine")


if __name__ == "__main__":
    unittest.main()
