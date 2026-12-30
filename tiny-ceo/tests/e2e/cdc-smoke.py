"""Real CDC verification: database write -> binary binlog event -> Kafka worker offset."""
import subprocess
from smoke import Office, uid

COMPOSE = ["docker", "compose", "-f", "compose.yaml", "-f", "compose.cdc.yaml"]


def compose(*args):
    subprocess.run([*COMPOSE, *args], check=True, timeout=150)


def verify(office, ticket_id):
    ticket = office.create(ticket_id=ticket_id, first_message_id=uid())
    snapshot = office.wait(lambda s: any(t["id"] == ticket_id and t["routingPhase"] == "OFFERED" for t in s["tickets"]))
    assert sum(t["id"] == ticket_id for t in snapshot["tickets"]) == 1
    return ticket


def probe(ticket_id):
    compose("exec", "-T", "event-worker", "java", "-cp", "/app/app.jar",
            "com.tinyceo.worker.OutboxProbe", ticket_id, "TICKET_CREATED")


def main():
    office = Office()
    office.state(office.recruit(), "ONLINE")
    ordinary = uid()
    verify(office, ordinary)
    probe(ordinary)

    # During a connector outage, the MySQL commit and durable routing must still work.
    compose("stop", "connect")
    delayed = uid()
    try:
        verify(office, delayed)
    finally:
        compose("start", "connect")
    # Debezium must resume from its saved position, including the event committed while it was down.
    probe(delayed)
    assert len([t for t in office.snapshot()["tickets"] if t["id"] in (ordinary, delayed)]) == 2
    print("PASS: raw CDC events, worker offsets, connector outage/restart, durable routing")


if __name__ == "__main__":
    main()
