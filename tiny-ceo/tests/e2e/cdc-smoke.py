"""Real CDC verification: database write -> binary binlog event -> Kafka worker offset."""
import subprocess
import time
from uuid import UUID
from smoke import Office, uid

COMPOSE = ["docker", "compose", "-f", "compose.yaml", "-f", "compose.cdc.yaml"]


def compose(*args):
    subprocess.run([*COMPOSE, *args], check=True, timeout=150)


def mysql(sql):
    result = subprocess.run([*COMPOSE, "exec", "-T", "mysql", "sh", "-ec",
                             'export MYSQL_PWD="$MYSQL_PASSWORD"; exec mysql -u"$MYSQL_USER" --batch --skip-column-names "$MYSQL_DATABASE"'],
                            input=sql, text=True, capture_output=True, check=True, timeout=20)
    return result.stdout.strip()


def event_where(ticket_id):
    return "aggregate_id=UNHEX('" + UUID(ticket_id).hex + "') AND event_type='TICKET_CREATED'"


def outbox_counts(ticket_id):
    return mysql("SELECT COUNT(*), COUNT(a.event_id) FROM event_outbox e "
                 "LEFT JOIN event_outbox_ack a ON a.event_id=e.event_id WHERE " + event_where(ticket_id))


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
    assert outbox_counts(ordinary) == "1\t1", "Real Kafka worker recorded delivery evidence"

    # During a connector outage, the MySQL commit and durable routing must still work.
    compose("stop", "connect")
    delayed = uid()
    try:
        verify(office, delayed)
        assert outbox_counts(delayed) == "1\t0", "SQL polling alone cannot acknowledge CDC delivery"

        # Backdate only a known delivered event's evidence in the disposable stack.
        # The live retention timer deletes it (and its FK child), while the delayed event survives.
        mysql("UPDATE event_outbox_ack a JOIN event_outbox e ON e.event_id=a.event_id "
              "SET a.acknowledged_at=TIMESTAMPADD(HOUR,-72,UTC_TIMESTAMP(3)) WHERE " + event_where(ordinary))
        deadline = time.monotonic() + 60
        while outbox_counts(ordinary) != "0\t0" and time.monotonic() < deadline:
            time.sleep(1)
        assert outbox_counts(ordinary) == "0\t0"
        assert outbox_counts(delayed) == "1\t0", "Undelivered event must survive retention"
    finally:
        compose("start", "connect")
    # Debezium must resume from its saved position, including the event committed while it was down.
    probe(delayed)
    assert outbox_counts(delayed) == "1\t1"
    # A subsequent insert proves the connector survives the acknowledged outbox DELETE operation.
    after_delete = uid()
    verify(office, after_delete)
    probe(after_delete)
    assert outbox_counts(after_delete) == "1\t1"
    assert len([t for t in office.snapshot()["tickets"] if t["id"] in (ordinary, delayed)]) == 2
    print("PASS: raw CDC events, worker offsets, acknowledged retention, outage/restart, durable routing")


if __name__ == "__main__":
    main()
