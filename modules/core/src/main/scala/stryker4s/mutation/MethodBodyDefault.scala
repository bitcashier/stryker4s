package stryker4s.mutation

import cats.data.NonEmptyVector
import cats.syntax.all.*
import stryker4s.extension.TreeExtensions.treeEq
import stryker4s.model.{BodyIsTheDefault, IgnoredMutationReason, NoDeclaredResultType, NoDefaultForResultType}

import scala.meta.*

/** Mutation level `method` (extreme mutation, as PIT's Descartes engine does it): the bodies a method's body is replaced
  * by, each a default value of the method's declared result type.
  *
  * Stryker4s reads syntax only, so the type is the one the method declares, matched by its name as written:
  *   - `Unit`: `()`
  *   - `Boolean`: `false` and `true` (two mutants, as Descartes makes)
  *   - `Int`, `Long`, `Short`, `Byte`, `Double`, `Float`: `0`; `BigDecimal`, `BigInt`: `BigDecimal(0)`, `BigInt(0)`
  *   - `String`: `""`
  *   - `Option[A]`: `None`
  *   - `List[A]`: `Nil`; the other collections in [[MethodBodyDefault.Collections]]: `<the type as written>.empty`
  *   - any other type that is also the type of one of the method's parameters: that parameter (an `A => A` identity)
  *
  * Any other result type (an abstract type, an effect, a type of the project's own) has no default that is safe to
  * construct: the method is skipped and reported as ignored with the reason.
  */
case object MethodBodyDefault extends MethodBody {

  /** The collections whose companion has an `empty`, by their simple name */
  val Collections: Set[String] = Set(
    "Seq",
    "IndexedSeq",
    "LinearSeq",
    "Iterable",
    "Vector",
    "Set",
    "Map",
    "SortedSet",
    "SortedMap",
    "ListSet",
    "ListMap",
    "TreeSet",
    "TreeMap",
    "HashSet",
    "HashMap",
    "Queue",
    "LazyList",
    "Chunk"
  )

  private val Numbers: Set[String] = Set("Int", "Long", "Short", "Byte", "Double", "Float")

  private val BigNumbers: Set[String] = Set("BigDecimal", "BigInt")

  /** The bodies `method` is replaced by, one mutant each, or why it is skipped */
  def replacementsFor(method: Defn.Def): Either[IgnoredMutationReason, NonEmptyVector[Term]] =
    method.decltpe match {
      case None             => NoDeclaredResultType.asLeft
      case Some(resultType) =>
        defaultsOf(resultType)
          .orElse(parameterOfType(method, resultType))
          .toRight(NoDefaultForResultType(resultType.text): IgnoredMutationReason)
          .flatMap(replacements =>
            NonEmptyVector
              .fromVector(replacements.filterNot(isEquivalent(method.body, _)))
              .toRight(BodyIsTheDefault)
          )
    }

  private def defaultsOf(resultType: Type): Option[NonEmptyVector[Term]] = resultType match {
    case SimpleName("Unit")                          => NonEmptyVector.one[Term](Lit.Unit()).some
    case SimpleName("Boolean")                       => NonEmptyVector.of[Term](Lit.Boolean(false), Lit.Boolean(true)).some
    case SimpleName("String")                        => NonEmptyVector.one[Term](Lit.String("")).some
    case SimpleName(name) if Numbers.contains(name)  => NonEmptyVector.one[Term](Lit.Int(0)).some
    case TermOf((companion, name)) if BigNumbers.contains(name) => NonEmptyVector.one[Term](zeroOf(companion)).some
    case applied: Type.Apply                         => emptyOf(applied.tpe).map(NonEmptyVector.one)
    case _                                           => none
  }

  private def emptyOf(constructor: Type): Option[Term] = constructor match {
    case SimpleName("Option")                            => Term.Name("None").some
    case SimpleName("List")                              => Term.Name("Nil").some
    case TermOf((term, name)) if Collections.contains(name) => Term.Select(term, Term.Name("empty")).some
    case _                                               => none
  }

  private def zeroOf(companion: Term.Ref): Term = Term.Apply(companion, Term.ArgClause(List(Lit.Int(0))))

  /** The first named parameter declared with exactly the result type: returning it makes the method an identity */
  private def parameterOfType(method: Defn.Def, resultType: Type): Option[NonEmptyVector[Term]] =
    method.paramClauseGroups
      .flatMap(_.paramClauses)
      .flatMap(_.values)
      .collectFirst {
        case Term.Param(_, name: Term.Name, Some(declared), _) if declared === resultType =>
          NonEmptyVector.one[Term](Term.Name(name.value))
      }

  /** Whether replacing `body` by `replacement` would change nothing: an empty block is `()` too */
  private def isEquivalent(body: Term, replacement: Term): Boolean = (body, replacement) match {
    case (Term.Block(Nil), _: Lit.Unit) => true
    case _                              => body === replacement
  }

  /** A type's simple name: `Option` for both `Option[A]`'s constructor and `scala.Option` */
  private object SimpleName {
    def unapply(tpe: Type): Option[String] = tpe match {
      case name: Type.Name     => name.value.some
      case select: Type.Select => select.name.value.some
      case _                   => none
    }
  }

  /** A type name as the term that names its companion, as written (`immutable.Seq` -> `immutable.Seq`), and its simple
    * name
    */
  private object TermOf {
    def unapply(tpe: Type): Option[(Term.Ref, String)] = tpe match {
      case name: Type.Name     => (Term.Name(name.value): Term.Ref, name.value).some
      case select: Type.Select => (Term.Select(select.qual, Term.Name(select.name.value)): Term.Ref, select.name.value).some
      case _                   => none
    }
  }
}
