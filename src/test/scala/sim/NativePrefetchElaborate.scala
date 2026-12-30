package OpenMc.sim

import circt.stage.ChiselStage

/** Emit only this memory subsystem, never overwrite a frozen full-chip build.
  * mode=store/controller/dual selects increasing integration scope.
  */
object NativePrefetchElaborate extends App {
  require(args.length == 2, "Usage: NativePrefetchElaborate <store|controller|dual> <output-dir>")
  def design = args(0) match {
    case "store" => new OpenMc.NativePrefetchStore()
    case "controller" => new YuQuanPrefetchController()
    case "dual" => new YuQuanDualChannel()
    case other => throw new IllegalArgumentException(s"Unknown mode $other")
  }
  ChiselStage.emitSystemVerilogFile(design,
    args = Array("--target-dir", args(1)),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info"))
}
