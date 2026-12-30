package OpenMc.sim

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable

class PrefetchReadCacheTest extends AnyFlatSpec with ChiselSim {
  private type Response = (BigInt, BigInt, Boolean, BigInt, BigInt)
  private val responses = mutable.Map.empty[PrefetchReadCache, mutable.Queue[Response]]
  private val requests = mutable.Map.empty[PrefetchReadCache, mutable.Queue[(BigInt, BigInt)]]
  private def advance(d: PrefetchReadCache, count: Int = 1): Unit = {
    for (_ <- 0 until count) {
      if (d.io.up.r.valid.peek().litToBoolean && d.io.up.r.ready.peek().litToBoolean) {
        val r = d.io.up.r.bits
        responses(d).enqueue((r.id.peek().litValue, r.data.peek().litValue,
          r.last.peek().litToBoolean, r.resp.peek().litValue, r.user.peek().litValue))
      }
      if (d.io.speculative.valid.peek().litToBoolean && d.io.speculative.ready.peek().litToBoolean) {
        requests(d).enqueue((d.io.speculative.bits.id.peek().litValue, d.io.speculative.bits.addr.peek().litValue))
      }
      if (d.io.down.ar.valid.peek().litToBoolean && d.io.down.ar.ready.peek().litToBoolean) {
        requests(d).enqueue((d.io.down.ar.bits.id.peek().litValue, d.io.down.ar.bits.addr.peek().litValue))
      }
      d.clock.step()
    }
  }

  private def init(d: PrefetchReadCache): Unit = {
    responses(d) = mutable.Queue.empty
    requests(d) = mutable.Queue.empty
    d.io.enable.poke(true.B)
    d.io.backendIdle.poke(true.B)
    d.io.speculative.ready.poke(false.B)
    d.io.hint.valid.poke(false.B)
    d.io.hint.bits.poke(0.U)
    d.io.writeAccepted.valid.poke(false.B)
    d.io.writeAccepted.bits.firstLine.poke(0.U)
    d.io.writeAccepted.bits.lastLine.poke(0.U)
    d.io.activeWrites.foreach { w =>
      w.valid.poke(false.B)
      w.bits.firstLine.poke(0.U)
      w.bits.lastLine.poke(0.U)
    }
    d.io.up.aw.valid.poke(false.B)
    d.io.up.w.valid.poke(false.B)
    d.io.up.b.ready.poke(true.B)
    d.io.up.ar.valid.poke(false.B)
    d.io.up.r.ready.poke(false.B)
    d.io.down.aw.ready.poke(true.B)
    d.io.down.w.ready.poke(true.B)
    d.io.down.b.valid.poke(false.B)
    d.io.down.ar.ready.poke(false.B)
    d.io.down.r.valid.poke(false.B)
  }
  private def checkAdmission(d: PrefetchReadCache): Unit = {
    val e = d.io.events
    assert(e.received.peek().litValue ==
      e.admitted.peek().litValue + e.duplicate.peek().litValue + e.admissionDrop.peek().litValue)
  }
  private def hint(d: PrefetchReadCache, addr: BigInt): Unit = {
    d.io.hint.bits.poke(addr.U)
    d.io.hint.valid.poke(true.B)
    checkAdmission(d)
    advance(d)
    d.io.hint.valid.poke(false.B)
  }
  private def takeAr(d: PrefetchReadCache, addr: Option[BigInt] = None): BigInt = {
    var ticks = 0
    d.io.down.ar.ready.poke(true.B)
    d.io.speculative.ready.poke(true.B)
    while (requests(d).isEmpty && ticks < 20) { advance(d); ticks += 1 }
    assert(requests(d).nonEmpty, "No AR was accepted")
    val (id, address) = requests(d).dequeue()
    addr.foreach(a => assert(address == a))
    d.io.down.ar.ready.poke(false.B)
    d.io.speculative.ready.poke(false.B)
    id
  }
  private def offerRequest(d: PrefetchReadCache, id: Int, addr: BigInt): Unit = {
    d.io.up.ar.bits.id.poke(id.U)
    d.io.up.ar.bits.addr.poke(addr.U)
    d.io.up.ar.bits.len.poke(1.U)
    d.io.up.ar.bits.size.poke(5.U)
    d.io.up.ar.bits.burst.poke(1.U)
    d.io.up.ar.bits.user.poke(0.U)
    d.io.up.ar.bits.qos.poke(0.U)
    d.io.up.ar.valid.poke(true.B)
  }
  private def request(d: PrefetchReadCache, id: Int, addr: BigInt): Unit = {
    offerRequest(d, id, addr)
    val wasReady = d.io.down.ar.ready.peek().litToBoolean
    if (!d.io.up.ar.ready.peek().litToBoolean) d.io.down.ar.ready.poke(true.B)
    var ticks = 0
    while (!d.io.up.ar.ready.peek().litToBoolean && ticks < 20) { advance(d); ticks += 1 }
    d.io.up.ar.ready.expect(true.B)
    advance(d)
    d.io.up.ar.valid.poke(false.B)
    d.io.down.ar.ready.poke(wasReady.B)
  }
  private def offerReturn(
    d: PrefetchReadCache, id: BigInt, data: Int, last: Boolean, resp: Int = 0, user: Int = 0
  ): Unit = {
    d.io.down.r.bits.id.poke(id.U)
    d.io.down.r.bits.data.poke(data.U)
    d.io.down.r.bits.resp.poke(resp.U)
    d.io.down.r.bits.user.poke(user.U)
    d.io.down.r.bits.last.poke(last.B)
    d.io.down.r.valid.poke(true.B)
  }
  private def returned(
    d: PrefetchReadCache, id: BigInt, data: Int, last: Boolean, resp: Int = 0, user: Int = 0
  ): Unit = {
    offerReturn(d, id, data, last, resp, user)
    val wasReady = d.io.up.r.ready.peek().litToBoolean
    if (id < (BigInt(1) << 18) - 256) d.io.up.r.ready.poke(true.B)
    var ticks = 0
    while (!d.io.down.r.ready.peek().litToBoolean && ticks < 20) { advance(d); ticks += 1 }
    d.io.down.r.ready.expect(true.B)
    advance(d)
    d.io.down.r.valid.poke(false.B)
    d.io.up.r.ready.poke(wasReady.B)
  }
  private def expectBeat(
    d: PrefetchReadCache, id: Int, data: Int, last: Boolean, resp: Int = 0, user: Int = 0
  ): Unit = {
    var ticks = 0
    d.io.up.r.ready.poke(true.B)
    while (responses(d).isEmpty && ticks < 20) { advance(d); ticks += 1 }
    assert(responses(d).nonEmpty, "No accepted response")
    assert(responses(d).dequeue() == ((BigInt(id), BigInt(data), last, BigInt(resp), BigInt(user))))
    d.io.up.r.ready.poke(false.B)
  }
  private def expectLine(
    d: PrefetchReadCache, id: Int, lo: Int, hi: Int, loResp: Int = 0, hiResp: Int = 0, user: Int = 0
  ): Unit = {
    expectBeat(d, id, lo, last = false, resp = loResp, user = user)
    expectBeat(d, id, hi, last = true, resp = hiResp, user = user)
  }
  private def holdResponse(d: PrefetchReadCache): Unit = {
    d.io.up.r.ready.poke(false.B)
    d.io.up.r.valid.expect(true.B)
    val fields = Seq(d.io.up.r.bits.id, d.io.up.r.bits.data, d.io.up.r.bits.resp, d.io.up.r.bits.user)
    val values = fields.map(_.peek().litValue)
    val last = d.io.up.r.bits.last.peek().litToBoolean
    for (_ <- 0 until 3) {
      advance(d)
      d.io.up.r.valid.expect(true.B)
      fields.zip(values).foreach { case (field, value) => field.expect(value.U) }
      d.io.up.r.bits.last.expect(last.B)
    }
  }

  behavior of "PrefetchReadCache"
  it should "retain a full speculative line without unsolicited R and return it using the real read ID" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      val token = takeAr(d)
      assert(token.testBit(17))
      returned(d, token, 101, last = false)
      returned(d, token, 202, last = true)
      advance(d, 3)
      d.io.up.r.valid.expect(false.B)
      request(d, 5, 0x80001000L)
      advance(d, 3)
      d.io.up.r.valid.expect(true.B)
      d.io.up.r.bits.id.expect(5.U)
      d.io.up.r.bits.data.expect(101.U)
      advance(d, 3)
      d.io.up.r.bits.data.expect(101.U)
      expectLine(d, 5, 101, 202)
      d.io.down.ar.valid.expect(false.B)
    }
  }
  it should "bind an ordinary read to an in-flight prefetch without issuing a duplicate DDR read" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      val token = takeAr(d)
      request(d, 7, 0x80001000L)
      d.io.down.ar.valid.expect(false.B)
      returned(d, token, 303, last = false)
      d.io.up.r.valid.expect(false.B)
      returned(d, token, 404, last = true)
      expectLine(d, 7, 303, 404)
    }
  }
  it should "poison an old in-flight fill on a same-address write and replay a bound read normally" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      val token = takeAr(d)
      request(d, 7, 0x80001000L)
      d.io.writeAccepted.bits.firstLine.poke((BigInt(0x80001000L) >> 6).U)
      d.io.writeAccepted.bits.lastLine.poke((BigInt(0x80001000L) >> 6).U)
      d.io.writeAccepted.valid.poke(true.B)
      advance(d)
      d.io.writeAccepted.valid.poke(false.B)
      returned(d, token, 111, last = false)
      returned(d, token, 222, last = true)
      d.io.up.r.valid.expect(false.B)
      assert(takeAr(d) == 7)
      returned(d, 7, 505, last = false)
      returned(d, 7, 606, last = true)
      expectLine(d, 7, 505, 606)
    }
  }
  it should "not issue disabled hints or hints overlapping a live write" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      d.io.enable.poke(false.B)
      hint(d, 0x80001000L)
      advance(d, 4)
      d.io.down.ar.valid.expect(false.B)
      d.io.enable.poke(true.B)
      d.io.activeWrites(0).valid.poke(true.B)
      d.io.activeWrites(0).bits.firstLine.poke((BigInt(0x80001000L) >> 6).U)
      d.io.activeWrites(0).bits.lastLine.poke((BigInt(0x80001000L) >> 6).U)
      hint(d, 0x80001000L)
      advance(d, 4)
      d.io.down.ar.valid.expect(false.B)
    }
  }
  it should "keep same-ID normal reads ordered instead of allowing a cache hit to overtake them" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      val token = takeAr(d)
      returned(d, token, 101, last = false)
      returned(d, token, 202, last = true)
      request(d, 5, 0x80002000L)
      assert(takeAr(d) == 5)
      request(d, 5, 0x80001000L)
      assert(takeAr(d) == 5) // Same ID is still outstanding: bypass the local hit.
      d.io.up.r.valid.expect(false.B)
      returned(d, 5, 11, last = false)
      returned(d, 5, 22, last = true)
      expectLine(d, 5, 11, 22)
      returned(d, 5, 101, last = false)
      returned(d, 5, 202, last = true)
      expectLine(d, 5, 101, 202)
    }
  }

  it should "not recycle an issued token for a conflicting line until all return beats drain" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      val token = takeAr(d)
      hint(d, 0x80001100L) // Same direct-mapped index, different tag.
      advance(d, 3)
      d.io.down.ar.valid.expect(false.B)
      returned(d, token, 101, last = false)
      returned(d, token, 202, last = true)
      request(d, 5, 0x80001000L)
      expectLine(d, 5, 101, 202)
    }
  }

  it should "discard a ready line when a write is accepted in the same cycle as its potential read hit" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      val token = takeAr(d)
      returned(d, token, 101, last = false)
      returned(d, token, 202, last = true)
      d.io.writeAccepted.bits.firstLine.poke((BigInt(0x80001000L) >> 6).U)
      d.io.writeAccepted.bits.lastLine.poke((BigInt(0x80001000L) >> 6).U)
      d.io.writeAccepted.valid.poke(true.B)
      request(d, 5, 0x80001000L)
      d.io.writeAccepted.valid.poke(false.B)
      assert(takeAr(d) == 5)
      d.io.up.r.valid.expect(false.B)
      returned(d, 5, 505, last = false)
      returned(d, 5, 606, last = true)
      expectLine(d, 5, 505, 606)
    }
  }

  it should "handle a new demand binding in the exact cycle of the final speculative return" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      val token = takeAr(d)
      returned(d, token, 101, last = false)
      d.io.down.r.bits.id.poke(token.U)
      d.io.down.r.bits.data.poke(202.U)
      d.io.down.r.bits.last.poke(true.B)
      d.io.down.r.bits.resp.poke(0.U)
      d.io.down.r.valid.poke(true.B)
      request(d, 5, 0x80001000L)
      d.io.down.r.valid.poke(false.B)
      expectLine(d, 5, 101, 202)
      d.io.down.ar.valid.expect(false.B)
    }
  }

  it should "reject a concurrent write hint and preserve invalidation before a later idle admission" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      val oldLine = BigInt(0x80001000L)
      val newLine = BigInt(0x80001100L)
      hint(d, oldLine)
      val token = takeAr(d)
      returned(d, token, 101, last = false)
      returned(d, token, 202, last = true)
      d.io.writeAccepted.bits.firstLine.poke((oldLine >> 6).U)
      d.io.writeAccepted.bits.lastLine.poke((oldLine >> 6).U)
      d.io.writeAccepted.valid.poke(true.B)
      d.io.hint.bits.poke(newLine.U)
      d.io.hint.valid.poke(true.B)
      checkAdmission(d)
      d.io.events.admitted.expect(0.U)
      d.io.events.rejectNormalWrite.expect(1.U)
      d.io.events.writeInvalidated.expect(1.U)
      advance(d)
      d.io.writeAccepted.valid.poke(false.B)
      d.io.hint.valid.poke(false.B)
      hint(d, newLine)
      val newToken = takeAr(d)
      returned(d, newToken, 303, last = false)
      returned(d, newToken, 404, last = true)
      request(d, 5, newLine)
      expectLine(d, 5, 303, 404)
      d.io.down.ar.valid.expect(false.B)
    }
  }

  it should "count a replaced uncommitted candidate once before issuing only its replacement" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 1, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      d.io.hint.bits.poke(BigInt(0x80001100L).U)
      d.io.hint.valid.poke(true.B)
      checkAdmission(d)
      d.io.events.admitted.expect(1.U)
      d.io.events.candidateDropped.expect(1.U)
      d.io.events.issued.expect(0.U)
      advance(d)
      d.io.hint.valid.poke(false.B)
      val token = takeAr(d, Some(BigInt(0x80001100L)))
      returned(d, token, 303, last = false)
      returned(d, token, 404, last = true)
      request(d, 5, 0x80001100L)
      expectLine(d, 5, 303, 404)
    }
  }

  it should "preserve same-ID normal-local-normal order with transparent R and stalled payloads" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 4, writeSlots = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      val token = takeAr(d)
      returned(d, token, 101, last = false)
      returned(d, token, 202, last = true)
      request(d, 5, 0x80002040L)
      assert(takeAr(d) == 5)
      offerReturn(d, 5, 11, last = false)
      holdResponse(d)
      d.io.down.r.ready.expect(false.B)
      expectBeat(d, 5, 11, last = false)
      d.io.down.r.valid.poke(false.B)
      offerReturn(d, 5, 22, last = true)
      holdResponse(d)
      expectBeat(d, 5, 22, last = true)
      d.io.down.r.valid.poke(false.B)
      request(d, 5, 0x80001000L)
      var ticks = 0
      while (!d.io.up.r.valid.peek().litToBoolean && ticks < 20) { advance(d); ticks += 1 }
      holdResponse(d)
      offerRequest(d, 5, 0x80002040L)
      d.io.down.ar.ready.poke(true.B)
      d.io.up.ar.ready.expect(false.B)
      expectLine(d, 5, 101, 202)
      request(d, 5, 0x80002040L)
      assert(takeAr(d) == 5)
      returned(d, 5, 33, last = false, resp = 2, user = 1)
      returned(d, 5, 44, last = true, resp = 3, user = 1)
      expectLine(d, 5, 33, 44, loResp = 2, hiResp = 3, user = 1)
      d.io.down.ar.valid.expect(false.B)
    }
  }

  for ((errorBeat, bind) <- Seq((0, true), (1, false))) {
    it should s"discard speculative beat-$errorBeat errors with bound=$bind and safely reuse the token" in {
      simulate(new PrefetchReadCache(entries = 4, maxInFlight = 1, normalSlots = 4, writeSlots = 4)) { d =>
        init(d)
        hint(d, 0x80001000L)
        val token = takeAr(d)
        if (bind) { request(d, 7, 0x80001000L) }
        returned(d, token, 101, last = false, resp = if (errorBeat == 0) 2 else 0)
        offerReturn(d, token, 202, last = true, resp = if (errorBeat == 1) 3 else 0)
        d.io.events.discardedOnReturn.expect((if (bind) 0 else 1).U)
        advance(d)
        d.io.down.r.valid.poke(false.B)
        d.io.up.r.valid.expect(false.B)
        if (!bind) { request(d, 7, 0x80001000L) }
        assert(takeAr(d, Some(BigInt(0x80001000L))) == 7)
        returned(d, 7, 505, last = false, resp = 2)
        returned(d, 7, 606, last = true, resp = 3)
        expectLine(d, 7, 505, 606, loResp = 2, hiResp = 3)
        hint(d, 0x80001100L)
        assert(takeAr(d, Some(BigInt(0x80001100L))) == token)
        returned(d, token, 707, last = false)
        returned(d, token, 808, last = true)
        request(d, 7, 0x80001100L)
        expectLine(d, 7, 707, 808)
        advance(d, 2)
        d.io.up.r.valid.expect(false.B)
        d.io.down.ar.valid.expect(false.B)
      }
    }
  }

  for (alreadyBound <- Seq(true, false)) {
    it should s"handle write plus speculative RLAST with alreadyBound=$alreadyBound exactly once" in {
      simulate(new PrefetchReadCache(entries = 4, maxInFlight = 1, normalSlots = 4, writeSlots = 4)) { d =>
        init(d)
        hint(d, 0x80001000L)
        val token = takeAr(d)
        if (alreadyBound) { request(d, 7, 0x80001000L) }
        returned(d, token, 101, last = false)
        if (alreadyBound) {
          offerRequest(d, 9, 0x80002040L)
          d.io.up.ar.ready.expect(false.B)
          advance(d) // Lock the offered ordinary AR without accepting it upstream.
        }
        d.io.writeAccepted.bits.firstLine.poke((BigInt(0x80001000L) >> 6).U)
        d.io.writeAccepted.bits.lastLine.poke((BigInt(0x80001000L) >> 6).U)
        d.io.writeAccepted.valid.poke(true.B)
        offerReturn(d, token, 202, last = true)
        if (alreadyBound) {
          advance(d)
        } else {
          offerRequest(d, 7, 0x80001000L)
          d.io.events.inflightBind.expect(0.U)
          request(d, 7, 0x80001000L)
        }
        d.io.down.r.valid.poke(false.B)
        d.io.writeAccepted.valid.poke(false.B)
        d.io.up.r.valid.expect(false.B)
        if (alreadyBound) {
          advance(d, 2)
          d.io.down.ar.bits.id.expect(9.U)
          d.io.down.ar.bits.addr.expect(BigInt(0x80002040L).U)
          d.io.events.retryBoundRead.expect(0.U)
          assert(takeAr(d) == 9)
          d.io.up.ar.valid.poke(false.B)
          offerRequest(d, 10, 0x80002080L)
          d.io.up.ar.ready.expect(false.B)
          assert(takeAr(d, Some(BigInt(0x80001000L))) == 7)
          request(d, 10, 0x80002080L)
          assert(takeAr(d) == 10)
          returned(d, 9, 11, last = false)
          returned(d, 9, 22, last = true)
          expectLine(d, 9, 11, 22)
        } else {
          assert(takeAr(d, Some(BigInt(0x80001000L))) == 7)
        }
        returned(d, 7, 505, last = false)
        returned(d, 7, 606, last = true)
        expectLine(d, 7, 505, 606)
        if (alreadyBound) {
          returned(d, 10, 33, last = false)
          returned(d, 10, 44, last = true)
          expectLine(d, 10, 33, 44)
        }
        advance(d, 2)
        d.io.up.r.valid.expect(false.B)
        d.io.down.ar.valid.expect(false.B)
      }
    }
  }

  it should "withdraw an uncommitted candidate on disable without holding ordinary AR" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 1, normalSlots = 4, writeSlots = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      d.io.speculative.valid.expect(true.B)
      d.io.down.ar.valid.expect(false.B)
      d.io.enable.poke(false.B)
      d.io.speculative.valid.expect(false.B)
      advance(d)
      d.io.enable.poke(true.B)
      d.io.speculative.valid.expect(false.B)
      hint(d, 0x80001000L)
      val token = takeAr(d)
      d.io.enable.poke(false.B)
      advance(d)
      d.io.enable.poke(true.B)
      returned(d, token, 101, last = false)
      returned(d, token, 202, last = true)
      d.io.up.r.valid.expect(false.B)
      request(d, 9, 0x80001000L)
      assert(takeAr(d, Some(BigInt(0x80001000L))) == BigInt(9))
    }
  }

  it should "reject new work while a normal read is outstanding and keep ordinary AR transparent" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 1, normalSlots = 4, writeSlots = 4)) { d =>
      init(d)
      request(d, 1, 0x80002000L)
      assert(takeAr(d) == BigInt(1))
      d.io.hint.valid.poke(true.B)
      d.io.hint.bits.poke(BigInt(0x80001000L).U)
      d.io.events.admitted.expect(0.U)
      d.io.events.rejectNormalRead.expect(1.U)
      advance(d)
      d.io.hint.valid.poke(false.B)
      d.io.speculative.valid.expect(false.B)
      returned(d, 1, 101, last = false)
      returned(d, 1, 202, last = true)
      hint(d, 0x80001000L)
      offerRequest(d, 2, 0x80003000L)
      d.io.speculative.ready.poke(true.B)
      d.io.down.ar.ready.poke(true.B)
      d.io.speculative.valid.expect(false.B)
      d.io.up.ar.ready.expect(true.B)
      d.io.down.ar.bits.id.expect(2.U)
      d.io.events.candidateBusyDrop.expect(1.U)
      advance(d)
      d.io.up.ar.valid.poke(false.B)
      d.io.speculative.valid.expect(false.B)
    }
  }

  it should "preserve ordinary 18-bit IDs with a set high bit outside the private speculative tail" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 4)) { d =>
      init(d)
      val ordinaryId = 0x20007
      request(d, ordinaryId, 0x80002000L)
      assert(takeAr(d) == ordinaryId)
      returned(d, ordinaryId, 11, last = false)
      returned(d, ordinaryId, 22, last = true)
      expectLine(d, ordinaryId, 11, 22)
      hint(d, 0x80001000L)
      val token = takeAr(d)
      assert(token >= (1 << 18) - 256)
      returned(d, token, 101, last = false)
      returned(d, token, 202, last = true)
      request(d, ordinaryId, 0x80001000L)
      expectLine(d, ordinaryId, 101, 202)
    }
  }

  it should "keep four completed lines in native cache while repeatedly reusing one candidate index" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 1, normalSlots = 8,
      writeSlots = 4, cacheEntries = 16, cacheWays = 4)) { d =>
      init(d)
      val base = BigInt(0x80001000L)
      for (i <- 0 until 4) {
        hint(d, base + i * 256)
        val token = takeAr(d)
        returned(d, token, 100 + i, last = false)
        returned(d, token, 200 + i, last = true)
        advance(d)
      }
      for (i <- 0 until 4) {
        request(d, 7, base + i * 256)
        expectLine(d, 7, 100 + i, 200 + i)
        d.io.down.ar.valid.expect(false.B)
      }
    }
  }

  it should "keep first return beats private across interleaved speculative tokens" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8,
      writeSlots = 4, cacheEntries = 16, cacheWays = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      val a = takeAr(d)
      hint(d, 0x80001040L)
      val b = takeAr(d)
      assert(a != b)
      returned(d, a, 101, last = false)
      returned(d, b, 303, last = false)
      returned(d, b, 404, last = true)
      returned(d, a, 202, last = true)
      request(d, 7, 0x80001000L)
      expectLine(d, 7, 101, 202)
      request(d, 8, 0x80001040L)
      expectLine(d, 8, 303, 404)
      d.io.down.ar.valid.expect(false.B)
    }
  }
  it should "hold a cache-hit AR for one cycle when an unrelated fill owns the single SRAM port" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8,
      writeSlots = 4, cacheEntries = 16, cacheWays = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      val a = takeAr(d)
      returned(d, a, 101, last = false)
      returned(d, a, 202, last = true)
      hint(d, 0x80001040L)
      val b = takeAr(d)
      returned(d, b, 303, last = false)
      offerReturn(d, b, 404, last = true)
      offerRequest(d, 7, 0x80001000L)
      d.io.up.ar.ready.expect(false.B)
      d.io.down.r.ready.expect(true.B)
      advance(d)
      d.io.down.r.valid.poke(false.B)
      request(d, 7, 0x80001000L)
      expectLine(d, 7, 101, 202)
      request(d, 8, 0x80001040L)
      expectLine(d, 8, 303, 404)
      d.io.down.ar.valid.expect(false.B)
    }
  }

  it should "classify normal demand and report bound wait without changing the data path" in {
    simulate(new PrefetchReadCache(entries = 4, maxInFlight = 2, normalSlots = 8,
      writeSlots = 4, cacheEntries = 16, cacheWays = 4)) { d =>
      init(d)
      hint(d, 0x80001000L)
      val token = takeAr(d)
      offerRequest(d, 7, 0x80001000L)
      d.io.up.ar.ready.expect(true.B)
      d.io.events.normalUpAr.expect(1.U)
      d.io.events.normalDownAr.expect(0.U)
      d.io.events.inflightBind.expect(1.U)
      d.io.events.readyHit.expect(0.U)
      advance(d)
      d.io.up.ar.valid.poke(false.B)
      d.io.promoted.valid.expect(true.B)
      d.io.promoted.bits.expect((token & 255).U)
      offerReturn(d, token, 101, last = false)
      advance(d)
      offerReturn(d, token, 202, last = true)
      assert(d.io.events.boundWaitCycles.peek().litValue > 0)
      assert(d.io.events.prefetchIssueToReturnCycles.peek().litValue > 0)
      advance(d)
      d.io.promoted.valid.expect(false.B)
      d.io.down.r.valid.poke(false.B)
      d.io.up.r.ready.poke(true.B)
      expectLine(d, 7, 101, 202)
      d.io.up.r.ready.poke(false.B)
    }
  }

}
