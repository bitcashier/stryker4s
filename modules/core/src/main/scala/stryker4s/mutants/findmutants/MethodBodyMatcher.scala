package stryker4s.mutants.findmutants

import cats.data.NonEmptyVector
import cats.syntax.all.*
import mutationtesting.cats.*
import stryker4s.config.Config
import stryker4s.extension.TreeExtensions.{PositionExtension, PrintExtension}
import stryker4s.model.{IgnoredMutationReason, MutantMetadata, MutatedCode, PlaceableTree}
import stryker4s.mutants.tree.{IgnoredMutations, Mutations}
import stryker4s.mutation.MethodBodyDefault

import scala.meta.*

import MutantMatcher.MutationMatcher

/** Mutation level `method` (extreme mutation): one mutant per method, its whole body replaced by a default value of its
  * result type ([[stryker4s.mutation.MethodBodyDefault]]). A method with no such default is reported as ignored, with
  * the reason, so the report counts the methods it skipped.
  */
class MethodBodyMatcher()(implicit config: Config) extends MutantMatcher {

  override def allMatchers: MutationMatcher = { case BodyOf(method) =>
    placeableTree => mutationsOf(method, placeableTree)
  }

  private def mutationsOf(method: Defn.Def, placeableTree: PlaceableTree): Either[IgnoredMutations, Mutations] =
    MethodBodyDefault.replacementsFor(method) match {
      case Left(reason)        => NonEmptyVector.one(skipped(method, reason)).asLeft
      case Right(replacements) =>
        val mutations = replacements.map(replacement =>
          MutatedCode(replaceBody(method.body, placeableTree, replacement), metadata(method, replacement))
        )
        MutationExclusions(mutations, MethodBodyDefault, method.body)
    }

  private def metadata(method: Defn.Def, replacement: Term): MutantMetadata = {
    val replacementText = replacement.syntaxFor(config.scalaDialect)
    MutantMetadata(
      method.body.text,
      replacementText,
      MethodBodyDefault.mutationName,
      method.body.pos.toLocation,
      s"Mutation level `method`: the body of `${method.name.value}` replaced by `$replacementText`".some
    )
  }

  private def skipped(method: Defn.Def, reason: IgnoredMutationReason): (MutatedCode, IgnoredMutationReason) =
    MutatedCode(
      method.body,
      MutantMetadata(
        method.body.text,
        "",
        MethodBodyDefault.mutationName,
        method.body.pos.toLocation,
        s"Mutation level `method`: `${method.name.value}` skipped".some
      )
    ) -> reason

  /** The placed tree with the method's body replaced. The body is the placed tree itself unless the traverser placed
    * the switch on a parent (a macro call's argument, which is reported as ignored)
    */
  private def replaceBody(body: Term, placeableTree: PlaceableTree, replacement: Term): Term =
    if (placeableTree.tree eq body) replacement
    else
      new Transformer {
        override protected def replaceSubtree(t: Tree): Tree = if (t eq body) replacement else null
      }.transform(placeableTree.tree) match {
        case term: Term => term
        case other      =>
          throw new RuntimeException(
            show"Could not replace the body of a method in a ${other.getClass().getSimpleName} (${body.pos.toLocation})"
          )
      }

  /** The method whose body this tree is */
  private object BodyOf {
    def unapply(tree: Tree): Option[Defn.Def] = tree.parent.collect {
      case method: Defn.Def if method.body eq tree => method
    }
  }
}
