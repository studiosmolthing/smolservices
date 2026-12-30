"""Real HTTP/GraphQL smoke test against the running Compose office."""
import concurrent.futures
import http.cookiejar
import json
import os
import time
import urllib.request
import uuid

ORIGIN = os.getenv("TINY_ORIGIN", "http://localhost:8080")
FIELDS = "id channel status routingPhase subject birbId offerId offeredBirbId version messages { id sender body }"
BIRB = "id name state connected chatUsed emailUsed chatMax emailMax version"
uid = lambda: str(uuid.uuid4())


class Office:
    def __init__(self):
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))
        self.post("/api/v1/guest-sessions", {})
        self.post("/api/v1/customer-sessions", {})

    def post(self, path, body):
        request = urllib.request.Request(ORIGIN + path, data=json.dumps(body).encode(), headers={
            "Content-Type": "application/json", "X-Tiny-Request": "1", "Origin": ORIGIN})
        with self.opener.open(request, timeout=20) as response:
            return json.load(response)

    def gql(self, query, variables=None, allow_error=False):
        result = self.post("/graphql", {"query": query, "variables": variables or {}})
        if not allow_error and result.get("errors"):
            raise AssertionError(result["errors"])
        return result if allow_error else result["data"]

    def snapshot(self):
        return self.gql("query { office { birbs { " + BIRB + " } tickets { " + FIELDS + " } } }")["office"]

    def recruit(self):
        return self.gql("mutation($id:ID!){recruitBirb(birbId:$id,name:\"Lulu\",species:\"cockatiel\",colour:\"lutino\"){" + BIRB + "}}", {"id": uid()})["recruitBirb"]

    def state(self, birb, state):
        return self.gql("mutation($id:ID!,$state:String!,$version:String!){changeBirbState(birbId:$id,state:$state,version:$version){" + BIRB + "}}", {"id": birb["id"], "state": state, "version": birb["version"]})["changeBirbState"]

    def create(self, channel="CHAT", ticket_id=None, first_message_id=None):
        return self.gql("mutation($id:ID!,$messageId:ID!,$channel:String!){createTicket(ticketId:$id,firstMessageId:$messageId,channel:$channel,customerName:\"Demo\",customerEmail:\"demo@example.test\",subject:\"Seed question\",message:\"Hello birb\"){" + FIELDS + "}}", {"id": ticket_id or uid(), "messageId": first_message_id or uid(), "channel": channel})["createTicket"]

    def accept(self, ticket):
        return self.gql("mutation($id:ID!,$offer:ID!,$version:String!){acceptOffer(ticketId:$id,offerId:$offer,version:$version){" + FIELDS + "}}", {"id": ticket["id"], "offer": ticket["offerId"], "version": ticket["version"]})["acceptOffer"]

    def close(self, ticket, allow_error=False):
        result = self.gql("mutation($id:ID!,$version:String!){closeTicket(ticketId:$id,version:$version){" + FIELDS + "}}", {"id": ticket["id"], "version": ticket["version"]}, allow_error)
        return result if allow_error else result["closeTicket"]

    def wait(self, predicate):
        for _ in range(50):
            snapshot = self.snapshot()
            if predicate(snapshot):
                return snapshot
            time.sleep(0.2)
        raise AssertionError("Timed out waiting for routing state")


def main():
    office = Office()
    assert office.snapshot() == {"birbs": [], "tickets": []}
    bird = office.recruit()
    bird = office.state(bird, "ONLINE")
    assert bird["connected"] and bird["chatMax"] == 5 and bird["emailMax"] == 5
    # Idempotent customer retry and concurrency: share immutable cookies in independent request sessions.
    ticket_id, message_id = uid(), uid()
    first = office.create(ticket_id=ticket_id, first_message_id=message_id)
    again = office.create(ticket_id=ticket_id, first_message_id=message_id)
    assert first["id"] == again["id"] and len(again["messages"]) == 1
    def create_next(_):
        client = object.__new__(Office)
        client.opener = urllib.request.build_opener()
        client.opener.addheaders = [("Cookie", "; ".join(c.name + "=" + c.value for c in office.jar))]
        return client.create()

    with concurrent.futures.ThreadPoolExecutor(max_workers=5) as executor:
        list(executor.map(create_next, range(5)))
    snapshot = office.wait(lambda s: len(s["tickets"]) == 6 and sum(t["routingPhase"] == "OFFERED" for t in s["tickets"]) == 5)
    assert snapshot["birbs"][0]["chatUsed"] == 5
    assert sum(t["routingPhase"] == "QUEUED" for t in snapshot["tickets"]) == 1
    offered = next(t for t in snapshot["tickets"] if t["routingPhase"] == "OFFERED")
    assigned = office.accept(offered)
    assert assigned["birbId"] == bird["id"]
    assert office.accept(offered)["birbId"] == bird["id"]
    reply = office.gql("mutation($id:ID!,$mid:ID!,$bird:ID!){reply(ticketId:$id,messageId:$mid,birbId:$bird,body:\"More seeds please.\"){" + FIELDS + "}}",
                       {"id": assigned["id"], "mid": uid(), "bird": bird["id"]})["reply"]
    assert reply["messages"][-1]["body"] == "More seeds please."
    stranger = Office()
    assert stranger.snapshot() == {"birbs": [], "tickets": []}
    denied = stranger.close(reply, allow_error=True)
    assert denied.get("errors"), "Guest accessing a different workspace should fail"
    closed = office.close(reply)
    assert closed["status"] == "CLOSED"
    assert office.close(reply)["status"] == "CLOSED"
    snapshot = office.wait(lambda s: all(t["routingPhase"] != "QUEUED" for t in s["tickets"]))
    assert snapshot["birbs"][0]["chatUsed"] == 5
    print("PASS: isolated guest, recruit, availability, six concurrent tickets/capacity, retry, accept, reply, close, re-route")


if __name__ == "__main__":
    main()
