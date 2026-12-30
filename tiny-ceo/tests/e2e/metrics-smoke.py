"""Opt-in real metrics Compose smoke. No external traffic; only synthetic demo data."""
import json
import time
import urllib.error
import urllib.parse
import urllib.request
from smoke import Office, ORIGIN, uid

PROMETHEUS = 'http://127.0.0.1:9091'


def query(expression):
    url = PROMETHEUS + '/api/v1/query?' + urllib.parse.urlencode({'query': expression})
    with urllib.request.urlopen(url, timeout=5) as response:
        result = json.load(response)
    assert result['status'] == 'success', result['status']
    rows = result['data']['result']
    return float(rows[0]['value'][1]) if rows else None


def wait(expression, predicate):
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        try:
            value = query(expression)
            if value is not None and predicate(value):
                return value
        except OSError:
            pass
        time.sleep(2)
    raise AssertionError('Metric did not reach expected value: ' + expression)


def main():
    wait('sum(up)', lambda value: value == 3)
    admission = 'sum(tinyceo_guest_admissions_total)'
    ticket = 'sum(tinyceo_tickets_created_total)'
    before_guests = wait(admission, lambda value: value >= 0)
    before_tickets = wait(ticket, lambda value: value >= 0)
    graph_errors = 'sum(tinyceo_graphql_errors_total)'
    before_errors = wait(graph_errors, lambda value: value >= 0)
    http_ok = 'sum(tinyceo_http_requests_total{status_class="2xx"})'
    before_http = wait(http_ok, lambda value: value >= 0)
    offers = 'sum(tinyceo_routing_offers_total)'
    before_offers = wait(offers, lambda value: value >= 0)
    wait('sum(tinyceo_routing_drains_success_total)', lambda value: value > 0)
    wait('sum(tinyceo_process_uptime_seconds)', lambda value: value > 0)
    office = Office()
    office.post('/api/v1/guest-sessions', {})  # repeat bootstrap, not a new account
    birb = office.recruit()
    office.state(birb, 'ONLINE')
    assert office.gql('query { nonexistentMetricTestField }', allow_error=True).get('errors')
    ticket_id, message_id = uid(), uid()
    office.create('EMAIL', ticket_id, message_id)
    office.create('EMAIL', ticket_id, message_id)  # idempotent replay
    wait(admission, lambda value: value == before_guests + 1)
    wait(ticket, lambda value: value == before_tickets + 1)
    wait(graph_errors, lambda value: value == before_errors + 1)
    wait(http_ok, lambda value: value > before_http)
    wait('sum(tinyceo_http_request_duration_seconds_count)', lambda value: value > 0)
    wait(offers, lambda value: value >= before_offers + 1)
    # The app ingress must never return Prometheus exposition, including on a static SPA fallback.
    try:
        with urllib.request.urlopen(ORIGIN + '/metrics', timeout=5) as response:
            body = response.read(131072)
            assert b'# HELP tinyceo_' not in body
    except urllib.error.HTTPError as error:
        assert error.code in (403, 404)
    print('PASS: private metrics targets, real admission/ticket/routing/HTTP/GraphQL/uptime counters, no duplicate ticket count or public metrics')


if __name__ == '__main__':
    main()
