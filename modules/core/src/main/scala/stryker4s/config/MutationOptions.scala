package stryker4s.config

/** How mutants are made from the code.
  *
  * @param macroCalls
  *   the calls whose arguments a macro reads as code, where no mutation switch can be placed
  * @param level
  *   what a mutant changes: one operator or expression (the default), or a whole method body
  */
final case class MutationOptions(macroCalls: Seq[String], level: MutationLevel)

/** What a mutant changes. */
sealed trait MutationLevel

object MutationLevel {

  /** Each mutant changes one operator, literal or method call (the setting's name `operator`, the default). Its score
    * is the mutation score.
    */
  case object Operator extends MutationLevel

  /** "Extreme mutation", as PIT's Descartes engine does it (the setting's name `method`): each method with a declared
    * result type gets one mutant (two for a `Boolean`) whose whole body is replaced by a default value of that type. A
    * survivor is a pseudo-tested method: its tests pass whatever it returns. It is a cheap first pass, far fewer
    * mutants than `operator`, and not a substitute for it: its score is not the mutation score.
    */
  case object Method extends MutationLevel
}
