package OpenMc.sim

import chisel3._
import chisel3.util._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec
import OpenMc.AXI_PARAM
import scala.collection.mutable
import scala.util.Random

/** Lane 0 uses the exact original Baiyang 82ae34ec routing helpers.
  * Lane 1 uses the production wrapper AND its new read router.
  * Deliberately ends at channel-bridge inputs: this is not a DRAM timing model.
  */
class BaiyangIngressLatencyHarness extends Module {
  val io = IO(new Bundle {
    val enable = Input(Bool())
    val up = Vec(2, new YuQuanAxiIO)
    val channel = Vec(2, Vec(2, Flipped(new YuQuanAxiIO)))
  })
  private val axiChannelAddrBit = 6

  // Drop external address bit 6 (channel selector) before passing local address to mc_top.
  private def axiChannelLocalAddr(addr: UInt): UInt =
    Cat(0.U(1.W), addr(AXI_PARAM.AXI_ADDRW - 1, axiChannelAddrBit + 1), addr(axiChannelAddrBit - 1, 0))

  private def routeAddr(
    in:      DecoupledIO[YuQuanAxiAddrBits],
    outs:    Seq[DecoupledIO[YuQuanAxiAddrBits]],
    routeQs: Seq[DecoupledIO[Bool]]
  ): Unit = {
    val hold = Module(new Queue(new YuQuanAxiAddrBits, 1, pipe = false, flow = false))
    hold.io.enq <> in
    val sel         = hold.io.deq.bits.addr(axiChannelAddrBit)
    val targetReady = VecInit(outs.map(_.ready))(sel)
    val routeReady  = routeQs.map(_.ready).reduce(_ && _)
    val canIssue    = hold.io.deq.valid && targetReady && routeReady
    hold.io.deq.ready := targetReady && routeReady
    routeQs.foreach { q => q.valid := canIssue; q.bits := sel }
    outs.zipWithIndex.foreach { case (out, ch) =>
      out.valid     := canIssue && (sel === ch.U)
      out.bits      := hold.io.deq.bits
      out.bits.addr := axiChannelLocalAddr(hold.io.deq.bits.addr)
    }
  }

  private def routeBySel[T <: Data](
    in: DecoupledIO[T], outs: Seq[DecoupledIO[T]], routeQ: DecoupledIO[Bool], popCond: T => Bool
  ): Unit = {
    val sel = routeQ.bits
    in.ready     := routeQ.valid && VecInit(outs.map(_.ready))(sel)
    routeQ.ready := in.fire && popCond(in.bits)
    outs.zipWithIndex.foreach { case (out, ch) =>
      out.valid := in.valid && routeQ.valid && (sel === ch.U)
      out.bits  := in.bits
    }
  }

  private def mergeBySel[T <: Data](
    out: DecoupledIO[T], ins: Seq[DecoupledIO[T]], routeQ: DecoupledIO[Bool], popCond: T => Bool
  ): Unit = {
    val sel = routeQ.bits
    out.valid    := routeQ.valid && VecInit(ins.map(_.valid))(sel)
    out.bits     := VecInit(ins.map(_.bits))(sel)
    routeQ.ready := out.fire && popCond(out.bits)
    ins.zipWithIndex.foreach { case (in, ch) =>
      in.ready := out.ready && routeQ.valid && (sel === ch.U)
    }
  }


  for (lane <- 0 until 2) {
    val controller = if (lane == 1) Some(Module(new YuQuanPrefetchController(
      entries = 4, maxInFlight = 2, normalSlots = 64, writeSlots = 512,
      cacheEntries = 16, cacheWays = 4, externalNativeStore = true, bankAware = true))) else None
    controller.foreach { c =>
      c.io.up <> io.up(lane)
      c.io.enable := io.enable
      c.io.backendIdle := true.B
      c.io.banks.get.foreach { bank =>
        bank.safe := true.B
        bank.open := 0.U.asTypeOf(bank.open)
      }
      val a = Module(new OpenMc.SharedNativeCacheArray(4, 4, 1000))
      a.io.prefetch <> c.io.nativeStore.get
      a.io.normalTagRead.valid := false.B
      a.io.normalTagRead.bits := 0.U
      a.io.normalTagWrite.valid := false.B
      a.io.normalTagWrite.bits := 0.U.asTypeOf(a.io.normalTagWrite.bits)
      a.io.normalDataRead.valid := true.B // Busy native SRAM must not delay an exact miss.
      a.io.normalDataRead.bits := 0.U
      a.io.normalDataWrite.valid := false.B
      a.io.normalDataWrite.bits := 0.U.asTypeOf(a.io.normalDataWrite.bits)
    }
    val frontend = controller.map(_.io.down).getOrElse(io.up(lane))
    val wRouteQ = Module(new Queue(Bool(), 256, pipe = false, flow = false))
    val bRouteQ = Module(new Queue(Bool(), 256, pipe = false, flow = false))
    val rRouteQ = Module(new Queue(Bool(), 256, pipe = false, flow = false))
    val channels = io.channel(lane).toSeq
    routeAddr(frontend.aw, channels.map(_.aw), Seq(wRouteQ.io.enq, bRouteQ.io.enq))
    routeBySel(frontend.w, channels.map(_.w), wRouteQ.io.deq, (w: YuQuanAxiWBits) => w.last)
    mergeBySel(frontend.b, channels.map(_.b), bRouteQ.io.deq, (_: YuQuanAxiBBits) => true.B)
    if (lane == 0) {
      routeAddr(frontend.ar, channels.map(_.ar), Seq(rRouteQ.io.enq))
    } else {
      val router = Module(new PrefetchReadRouter)
      router.io.normal <> frontend.ar
      router.io.speculative <> controller.get.io.speculative
      router.io.channel.zip(channels).foreach { case (out, ch) => out <> ch.ar }
      router.io.route <> rRouteQ.io.enq
    }
    if (lane == 0) {
      mergeBySel(frontend.r, channels.map(_.r), rRouteQ.io.deq, (r: YuQuanAxiRBits) => r.last)
    } else {
      val responseRouter = Module(new PrefetchResponseRouter)
      responseRouter.io.channel.zip(channels).foreach { case (in, ch) => in <> ch.r }
      responseRouter.io.route <> rRouteQ.io.deq
      frontend.r <> responseRouter.io.out
    }
  }
}

class BaiyangIngressLatencyTest extends AnyFlatSpec with ChiselSim {
  private def address(bits: YuQuanAxiAddrBits, channel: Int, read: Boolean): Unit = {
    bits.id.poke(7.U)
    bits.addr.poke((BigInt(0x80001000L) + channel * 64).U)
    bits.len.poke((if (read) 1 else 0).U)
    bits.size.poke(5.U)
    bits.burst.poke(1.U)
    bits.user.poke(0.U)
    bits.qos.poke(0.U)
  }
  private def init(d: BaiyangIngressLatencyHarness, enabled: Boolean): Unit = {
    d.io.enable.poke(enabled.B)
    for (lane <- 0 until 2) {
      val up = d.io.up(lane)
      up.aw.valid.poke(false.B)
      up.w.valid.poke(false.B)
      up.b.ready.poke(true.B)
      up.ar.valid.poke(false.B)
      up.r.ready.poke(true.B)
      for (ch <- 0 until 2) {
        val down = d.io.channel(lane)(ch)
        down.aw.ready.poke(true.B)
        down.w.ready.poke(true.B)
        down.b.valid.poke(false.B)
        down.b.bits.id.poke(7.U)
        down.b.bits.resp.poke(0.U)
        down.b.bits.user.poke(0.U)
        down.ar.ready.poke(true.B)
        down.r.valid.poke(false.B)
        down.r.bits.id.poke(7.U)
        down.r.bits.resp.poke(0.U)
        down.r.bits.user.poke(0.U)
        down.r.bits.data.poke(0.U)
        down.r.bits.last.poke(false.B)
      }
    }
  }
  private def fire(channel: DecoupledIO[_ <: Data]): Boolean =
    channel.valid.peek().litToBoolean && channel.ready.peek().litToBoolean

  private def sameUInts(a: Seq[UInt], b: Seq[UInt]): Unit =
    a.zip(b).foreach { case (x, y) => x.expect(y.peek()) }
  private def sameAddress(a: YuQuanAxiAddrBits, b: YuQuanAxiAddrBits): Unit =
    sameUInts(Seq(a.id, a.addr, a.len, a.size, a.burst, a.user, a.qos),
      Seq(b.id, b.addr, b.len, b.size, b.burst, b.user, b.qos))

  behavior of "original Baiyang ingress versus added prefetch wrapper"
  for (enabled <- Seq(false, true); ch <- 0 until 2) {
    it should s"measure ordinary read channels with prefetchEnable=$enabled channel=$ch" in {
      simulate(new BaiyangIngressLatencyHarness) { d =>
        init(d, enabled)
        val arUp = Array.fill(2)(-1)
        val arDown = Array.fill(2)(-1)
        val first = Array.fill(2)(-1)
        val last = Array.fill(2)(-1)
        val returned = Array.fill(2)(0)
        val due = Array.fill(2)(Int.MaxValue)
        for (lane <- 0 until 2) address(d.io.up(lane).ar.bits, ch, read = true)
        for (tick <- 0 until 40) {
          for (lane <- 0 until 2) {
            val up = d.io.up(lane)
            val down = d.io.channel(lane)(ch)
            up.ar.valid.poke((arUp(lane) < 0).B)
            down.r.valid.poke((tick >= due(lane) && returned(lane) < 2).B)
            down.r.bits.data.poke((101 + returned(lane)).U)
            down.r.bits.last.poke((returned(lane) == 1).B)
          }
          for (lane <- 0 until 2) {
            val up = d.io.up(lane)
            val down = d.io.channel(lane)(ch)
            if (fire(up.ar)) arUp(lane) = tick
            if (fire(down.ar)) { arDown(lane) = tick; due(lane) = tick + 20 }
            if (fire(down.r)) returned(lane) += 1
            if (fire(up.r)) {
              up.r.bits.id.expect(7.U)
              if (first(lane) < 0) first(lane) = tick
              if (up.r.bits.last.peek().litToBoolean) last(lane) = tick
            }
          }
          d.clock.step()
        }
        assert(arUp.toSeq == Seq(0, 0))
        assert(arDown.toSeq == Seq(1, 1))
        assert(first.toSeq == Seq(21, 21))
        assert(last.toSeq == Seq(22, 22))
        println(s"BAIYANG_LATENCY,read,enabled=$enabled,ch=$ch,upAR=${arUp.mkString(":")},channelAR=${arDown.mkString(":")},firstR=${first.mkString(":")},lastR=${last.mkString(":")}")
      }
    }
    it should s"measure ordinary write channels with prefetchEnable=$enabled channel=$ch" in {
      simulate(new BaiyangIngressLatencyHarness) { d =>
        init(d, enabled)
        val awUp = Array.fill(2)(-1)
        val awDown = Array.fill(2)(-1)
        val wUp = Array.fill(2)(-1)
        val wDown = Array.fill(2)(-1)
        val bDown = Array.fill(2)(-1)
        val bUp = Array.fill(2)(-1)
        val due = Array.fill(2)(Int.MaxValue)
        for (lane <- 0 until 2) {
          address(d.io.up(lane).aw.bits, ch, read = false)
          d.io.up(lane).w.bits.data.poke(101.U)
          d.io.up(lane).w.bits.strb.poke("hffffffff".U)
          d.io.up(lane).w.bits.last.poke(true.B)
          d.io.up(lane).w.bits.user.poke(0.U)
        }
        for (tick <- 0 until 40) {
          for (lane <- 0 until 2) {
            d.io.up(lane).aw.valid.poke((awUp(lane) < 0).B)
            d.io.up(lane).w.valid.poke((wUp(lane) < 0).B)
            d.io.channel(lane)(ch).b.valid.poke((tick >= due(lane) && bDown(lane) < 0).B)
          }
          for (lane <- 0 until 2) {
            val up = d.io.up(lane)
            val down = d.io.channel(lane)(ch)
            if (fire(up.aw)) awUp(lane) = tick
            if (fire(down.aw)) awDown(lane) = tick
            if (fire(up.w)) wUp(lane) = tick
            if (fire(down.w)) { wDown(lane) = tick; due(lane) = tick + 20 }
            if (fire(down.b)) bDown(lane) = tick
            if (fire(up.b)) bUp(lane) = tick
          }
          d.clock.step()
        }
        assert(awUp.toSeq == Seq(0, 0))
        assert(awDown.toSeq == Seq(1, 1))
        assert(wUp.toSeq == Seq(2, 2))
        assert(wDown.toSeq == Seq(2, 2))
        assert(bDown.toSeq == Seq(22, 22))
        assert(bUp.toSeq == Seq(22, 22))
        println(s"BAIYANG_LATENCY,write,enabled=$enabled,ch=$ch,upAW=${awUp.mkString(":")},channelAW=${awDown.mkString(":")},upW=${wUp.mkString(":")},channelW=${wDown.mkString(":")},channelB=${bDown.mkString(":")},upB=${bUp.mkString(":")}")
      }
    }
  }
  for (enabled <- Seq(false, true)) {
    it should s"match original Baiyang cycle-for-cycle under mixed pressure and backpressure enabled=$enabled" in {
      simulate(new BaiyangIngressLatencyHarness) { d =>
        init(d, enabled)
        val rng = new Random(719)
        val count = 300
        val writes = Array.fill(2, 2)(mutable.Queue.empty[Int])
        val bq = Array.fill(2, 2)(mutable.Queue.empty[(Int, Int)])
        val rq = Array.fill(2, 2)(mutable.Queue.empty[(Int, Int, Int)])
        var ar = 0; var aw = 0; var w = 0
        var arValid = false; var awValid = false; var wValid = false
        val readDone = Array(0, 0)
        val writeDone = Array(0, 0)
        val readBeats = Array(0, 0)
        var peakRead = 0; var peakWrite = 0
        for (tick <- 0 until 3000) {
          if (!arValid && ar < count && rng.nextBoolean()) arValid = true
          if (!awValid && aw < count && rng.nextBoolean()) awValid = true
          if (!wValid && w < count && rng.nextBoolean()) wValid = true
          val upRReady = rng.nextInt(4) != 0
          val upBReady = rng.nextInt(4) != 0
          for (lane <- 0 until 2) {
            val up = d.io.up(lane)
            address(up.ar.bits, ar % 2, read = true)
            up.ar.bits.id.poke((ar % 16).U)
            up.ar.bits.addr.poke((BigInt(0x80000000L) + ar * 64).U)
            up.ar.valid.poke(arValid.B)
            address(up.aw.bits, aw % 2, read = false)
            up.aw.bits.id.poke((aw % 16).U)
            up.aw.bits.addr.poke((BigInt(0x90000000L) + aw * 64).U)
            up.aw.valid.poke(awValid.B)
            up.w.bits.data.poke((w + 101).U)
            up.w.bits.strb.poke("hffffffff".U)
            up.w.bits.last.poke(true.B)
            up.w.bits.user.poke(0.U)
            up.w.valid.poke(wValid.B)
            up.r.ready.poke(upRReady.B)
            up.b.ready.poke(upBReady.B)
          }
          for (ch <- 0 until 2) {
            val arReady = rng.nextInt(4) != 0
            val awReady = rng.nextInt(4) != 0
            val wReady = rng.nextInt(4) != 0
            for (lane <- 0 until 2) {
              val down = d.io.channel(lane)(ch)
              down.ar.ready.poke(arReady.B)
              down.aw.ready.poke(awReady.B)
              down.w.ready.poke(wReady.B)
              down.b.valid.poke(bq(lane)(ch).headOption.exists(_._2 <= tick).B)
              bq(lane)(ch).headOption.foreach { case (n, _) =>
                down.b.bits.id.poke((n % 16).U)
                down.b.bits.resp.poke((n % 3).U)
                down.b.bits.user.poke((n % 2).U)
              }
              down.r.valid.poke(rq(lane)(ch).headOption.exists(_._3 <= tick).B)
              rq(lane)(ch).headOption.foreach { case (n, beat, _) =>
                down.r.bits.id.poke((n % 16).U)
                down.r.bits.data.poke((10001 + n * 2 + beat).U)
                down.r.bits.last.poke((beat == 1).B)
              }
            }
          }
          val a = d.io.up(0); val b = d.io.up(1)
          for ((left, right) <- Seq((a.ar, b.ar), (a.aw, b.aw))) {
            if (left.valid.peek().litToBoolean) left.ready.expect(right.ready.peek())
          }
          if (a.w.valid.peek().litToBoolean) a.w.ready.expect(b.w.ready.peek())
          a.r.valid.expect(b.r.valid.peek())
          a.b.valid.expect(b.b.valid.peek())
          if (a.r.valid.peek().litToBoolean) {
            sameUInts(Seq(a.r.bits.id, a.r.bits.data, a.r.bits.resp, a.r.bits.user),
              Seq(b.r.bits.id, b.r.bits.data, b.r.bits.resp, b.r.bits.user))
            a.r.bits.last.expect(b.r.bits.last.peek())
          }
          if (a.b.valid.peek().litToBoolean)
            sameUInts(Seq(a.b.bits.id, a.b.bits.resp, a.b.bits.user), Seq(b.b.bits.id, b.b.bits.resp, b.b.bits.user))
          for (ch <- 0 until 2) {
            val x = d.io.channel(0)(ch); val y = d.io.channel(1)(ch)
            x.ar.valid.expect(y.ar.valid.peek())
            x.aw.valid.expect(y.aw.valid.peek())
            x.w.valid.expect(y.w.valid.peek())
            if (x.ar.valid.peek().litToBoolean) sameAddress(x.ar.bits, y.ar.bits)
            if (x.aw.valid.peek().litToBoolean) sameAddress(x.aw.bits, y.aw.bits)
            if (x.w.valid.peek().litToBoolean) {
              sameUInts(Seq(x.w.bits.data, x.w.bits.strb, x.w.bits.user), Seq(y.w.bits.data, y.w.bits.strb, y.w.bits.user))
              x.w.bits.last.expect(y.w.bits.last.peek())
            }
            if (x.r.valid.peek().litToBoolean) x.r.ready.expect(y.r.ready.peek())
            if (x.b.valid.peek().litToBoolean) x.b.ready.expect(y.b.ready.peek())
          }
          for (lane <- 0 until 2; ch <- 0 until 2) {
            val down = d.io.channel(lane)(ch)
            if (fire(down.ar)) {
              val n = ((down.ar.bits.addr.peek().litValue - BigInt(0x40000000L)) / 64).toInt
              rq(lane)(ch).enqueue((n * 2 + ch, 0, math.max(1000, tick + 20)))
            }
            if (fire(down.aw)) {
              val n = ((down.aw.bits.addr.peek().litValue - BigInt(0x48000000L)) / 64).toInt
              writes(lane)(ch).enqueue(n * 2 + ch)
            }
            if (fire(down.w)) {
              assert(writes(lane)(ch).nonEmpty)
              bq(lane)(ch).enqueue((writes(lane)(ch).dequeue(), math.max(1000, tick + 20)))
            }
            if (fire(down.b)) bq(lane)(ch).dequeue()
            if (fire(down.r)) {
              val (n, beat, due) = rq(lane)(ch).dequeue()
              if (beat == 0) rq(lane)(ch).prepend((n, 1, due))
            }
          }
          for (lane <- 0 until 2) {
            val up = d.io.up(lane)
            if (fire(up.r)) {
              val n = readBeats(lane) / 2
              up.r.bits.id.expect((n % 16).U)
              up.r.bits.data.expect((10001 + readBeats(lane)).U)
              readBeats(lane) += 1
              if (up.r.bits.last.peek().litToBoolean) readDone(lane) += 1
            }
            if (fire(up.b)) {
              val n = writeDone(lane)
              up.b.bits.id.expect((n % 16).U)
              up.b.bits.resp.expect((n % 3).U)
              up.b.bits.user.expect((n % 2).U)
              writeDone(lane) += 1
            }
          }
          if (fire(a.ar)) { ar += 1; arValid = false }
          if (fire(a.aw)) { aw += 1; awValid = false }
          if (fire(a.w)) { w += 1; wValid = false }
          peakRead = math.max(peakRead, ar - readDone(0))
          peakWrite = math.max(peakWrite, aw - writeDone(0))
          d.clock.step()
        }
        assert(ar == count && aw == count && w == count)
        assert(readDone.toSeq == Seq(count, count) && writeDone.toSeq == Seq(count, count))
        assert(peakRead >= 256 && peakWrite >= 256)
        println(s"BAIYANG_PRESSURE,enabled=$enabled,reads=$count,writes=$count,peakRead=$peakRead,peakWrite=$peakWrite,cycles=3000,all_handshakes_identical=true")
      }
    }
  }

}
