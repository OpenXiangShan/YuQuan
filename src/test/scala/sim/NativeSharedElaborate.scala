package OpenMc.sim

import circt.stage.ChiselStage

/** Emit the actual production topology without overwriting any frozen EMU. */
object NativeSharedElaborate extends App {
  require(args.length == 1, "Usage: NativeSharedElaborate <output-dir>")
  ChiselStage.emitCHIRRTLFile(new YuQuanDualChannel,
    args = Array("--target-dir", args(0)))
}
