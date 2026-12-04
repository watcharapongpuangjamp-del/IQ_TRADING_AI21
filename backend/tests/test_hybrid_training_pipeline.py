from app.hybrid.training_pipeline import (
    ChampionChallengerGate, LocalModelRegistry, LogisticTrainingPipeline, TrainingExample,
)


def samples(count=60):
    rows = []
    for i in range(count):
        x = float(i % 10) / 10.0
        rows.append(TrainingExample({"momentum": x, "spread": x * 0.5}, int(x >= 0.5)))
    return tuple(rows)


def test_logistic_pipeline_trains_and_evaluates_on_separate_holdout():
    rows = samples()
    train, holdout = rows[:40], rows[40:]
    pipeline = LogisticTrainingPipeline(epochs=500, minimum_samples=20)
    artifact = pipeline.train(train, model_id="candidate-1")
    metrics = pipeline.evaluate(artifact, holdout)
    assert artifact.train_samples == 40
    assert metrics.samples == 20
    assert metrics.accuracy >= 0.75


def test_training_rejects_insufficient_or_single_class_data():
    pipeline = LogisticTrainingPipeline(minimum_samples=20)
    try:
        pipeline.train(samples(10))
    except ValueError:
        pass
    else:
        raise AssertionError("Insufficient data must fail")
    one_class = tuple(TrainingExample({"x": float(i)}, 1) for i in range(20))
    try:
        pipeline.train(one_class)
    except ValueError:
        pass
    else:
        raise AssertionError("Single-class data must fail")


def test_registry_saves_loads_and_promotes_explicitly(tmp_path):
    pipeline = LogisticTrainingPipeline(epochs=300, minimum_samples=20)
    train, holdout = samples()[:40], samples()[40:]
    artifact = pipeline.train(train, model_id="candidate-2")
    metrics = pipeline.evaluate(artifact, holdout)
    registry = LocalModelRegistry(tmp_path / "models.sqlite3")
    registry.save(artifact, metrics)
    assert registry.load("candidate-2") == artifact
    assert registry.champion_id() is None
    registry.promote("candidate-2")
    assert registry.champion_id() == "candidate-2"


def test_challenger_gate_requires_holdout_improvement():
    gate = ChampionChallengerGate(minimum_samples=20, minimum_log_loss_improvement=0.01)
    report = gate.compare(
        champion_id="champion", challenger_id="challenger",
        champion_metrics=type("M", (), {"samples": 20, "accuracy": 0.8, "log_loss": 0.5})(),
        challenger_metrics=type("M", (), {"samples": 20, "accuracy": 0.85, "log_loss": 0.4})(),
    )
    assert report.eligible_for_promotion
    rejected = gate.compare(
        champion_id="champion", challenger_id="bad",
        champion_metrics=type("M", (), {"samples": 20, "accuracy": 0.8, "log_loss": 0.5})(),
        challenger_metrics=type("M", (), {"samples": 20, "accuracy": 0.7, "log_loss": 0.49})(),
    )
    assert not rejected.eligible_for_promotion
