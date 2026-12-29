import custom_components  # noqa: F401  (ours, before the test library adds its own)
import pytest


@pytest.fixture(autouse=True)
def _custom(enable_custom_integrations):
    yield
