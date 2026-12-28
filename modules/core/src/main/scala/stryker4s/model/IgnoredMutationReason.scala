package stryker4s.model

/** Reason why a mutator did not produce a mutant
  */
sealed trait IgnoredMutationReason {
  def explanation: String
}

/** A mutation was excluded through user configuration
  */
case object MutationExcluded extends IgnoredMutationReason {
  def explanation: String = "Mutation was excluded by user configuration"
}

/** Weapon-regeX gave a failure when parsing a regular expression
  */
final case class RegexParseError(pattern: String, message: String) extends IgnoredMutationReason {
  def explanation: String =
    s"The Regex parser of weapon-regex couldn't parse this regex pattern: '$pattern'. Please report this issue at https://github.com/stryker-mutator/weapon-regex/issues. Inner error: $message"
}

final case class NoRegexMutationsFound(pattern: String) extends IgnoredMutationReason {
  def explanation: String = s"No mutations found in this regular expression: '$pattern'"
}

/** The statement is closed by an `end` marker, and there is no parent term to place the mutation switch on instead.
  * Replacing the statement itself would leave the marker misaligned.
  */
case object ClosedByEndMarker extends IgnoredMutationReason {
  def explanation: String =
    "This statement is closed by an `end` marker, so a mutation switch can not be placed on it"
}

/** The code is in the body of an `inline` definition, which is expanded at each call site. A mutation switch would be
  * expanded with it, where macros and inline matches that need the original code can not compile it.
  */
case object InlineDefinition extends IgnoredMutationReason {
  def explanation: String =
    "This code is in an `inline` definition, which is expanded at its call sites, so a mutation switch can not be placed in it"
}

/** The statement holding the mutation is so large that a mutation switch with all of its mutants would not fit in a JVM
  * method. Each mutant repeats the whole statement, so the mutants beyond what fits are left out.
  */
case object MutationSwitchTooLarge extends IgnoredMutationReason {
  def explanation: String =
    "The statement holding this mutation is too large to repeat once per mutant in a mutation switch within the JVM's 64 KB method limit"
}

/** The code is an argument of a call configured in `macro-calls`, such as Quill's `quote` or `run`. The macro reads the
  * argument as code (a quoted query, for example), and a mutation switch in it is code it can not translate.
  */
final case class MacroArgument(call: String) extends IgnoredMutationReason {
  def explanation: String =
    s"This code is an argument of `$call`, a macro call configured in `macro-calls`, so a mutation switch can not be placed in it"
}

/** Mutation level `method` (extreme mutation): the method declares no result type. Stryker4s reads syntax only, with no
  * type information, so it can not pick a default value for an inferred one.
  */
case object NoDeclaredResultType extends IgnoredMutationReason {
  def explanation: String =
    "Mutation level `method`: this method declares no result type, and without type information there is no default to replace its body with"
}

/** Mutation level `method` (extreme mutation): there is no default value that is safe to construct for the method's
  * result type (an abstract type, an effect, a type of the project's own)
  */
final case class NoDefaultForResultType(resultType: String) extends IgnoredMutationReason {
  def explanation: String =
    s"Mutation level `method`: there is no default value for the result type `$resultType` to replace this method's body with"
}

/** Mutation level `method` (extreme mutation): the method's body already is the default of its result type, so the
  * mutant would be equivalent to the original
  */
case object BodyIsTheDefault extends IgnoredMutationReason {
  def explanation: String =
    "Mutation level `method`: this method's body already is the default of its result type, so replacing it changes nothing"
}
