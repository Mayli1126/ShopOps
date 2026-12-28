"""Customer-service three-way intent recognition (T24 P0-2)."""
from app.intent.contracts import (
    INTENT_LABELS,
    INTENT_NAMES,
    INTENTS,
    IntentCandidate,
    IntentRecognitionResult,
)
from app.intent.entities import extract_entities
from app.intent.examples import INTENT_EXAMPLES
from app.intent.recognizer import IntentRecognizer, create_intent_recognizer
from app.intent.rules import RuleIntentLayer
from app.intent.vector_index import IntentExampleIndex, intent_collection_name

__all__ = [
    "INTENT_EXAMPLES",
    "INTENT_LABELS",
    "INTENT_NAMES",
    "INTENTS",
    "IntentCandidate",
    "IntentExampleIndex",
    "IntentRecognitionResult",
    "IntentRecognizer",
    "RuleIntentLayer",
    "create_intent_recognizer",
    "extract_entities",
    "intent_collection_name",
]
