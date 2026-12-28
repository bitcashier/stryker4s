package stryker4s.mutants.tree

import cats.Monoid
import cats.data.NonEmptyVector
import cats.syntax.all.*
import stryker4s.extension.TreeExtensions.*
import stryker4s.model.{IgnoredMutationReason, MutationScope, MutationSwitchTooLarge, PlaceableTree}
import stryker4s.mutants.TreeTraverser
import stryker4s.mutants.findmutants.MutantMatcher

import scala.meta.Tree

class MutantCollector(traverser: TreeTraverser, matcher: MutantMatcher) {

  /** The tree the mutations of a node are placed on, or the tree they are reported on when they can not be placed
    */
  private type Placement = Either[(PlaceableTree, IgnoredMutationReason), PlaceableTree]

  /** The mutations in `tree` that `scope` keeps: ignored and placed alike, before the switch budget is spent, so a
    * mutation left out of the scope takes no place in a switch
    */
  def apply(tree: Tree, scope: MutationScope): (Vector[IgnoredMutation], Map[PlaceableTree, Mutations]) = {

    // PartialFunction to check if the currently-visiting tree node is a node where we can place mutants
    val canPlaceF: PartialFunction[Tree, Placement] =
      Function
        .unlift(traverser.canPlace)
        .andThen(_.bimap({ case (t, reason) => PlaceableTree(t) -> reason }, PlaceableTree(_)))

    // PartialFunction that _sometimes_ matches and returns the mutations at a PlaceableTree `NonEmptyList[Mutant]`
    val onEnterF = matcher.allMatchers.andThen(f =>
      (placement: Placement) =>
        placement match {
          case Right(p) => p -> f(p)
          // Nothing can hold a mutation switch here, so report the mutations as ignored instead of dropping them
          case Left((p, reason)) => p -> f(p).fold(identity, _.tupleRight(reason)).asLeft[Mutations]
        }
    )

    // Walk through the tree and create a Map of PlaceableTree and Mutants
    val collected: Seq[(PlaceableTree, Either[IgnoredMutations, Mutations])] =
      tree.collectWithContext(canPlaceF)(onEnterF).reverse.flatMap { case (placement, mutations) =>
        inScope(mutations, scope).map(placement -> _)
      }

    // IgnoredMutations are grouped by PlaceableTree, but we want all IgnoredMutations per file, which we can do with a combineAll
    val (ignored, found) = Monoid.combineAll(
      collected.map {
        case (_, Left(m))  => (m.toVector, Map.empty[PlaceableTree, Mutations])
        case (p, Right(m)) => (Vector.empty, Map(p -> m))
      }
    )

    // Only the placements over the budget change, so the others keep their order (and with it their mutant ids)
    found.foldLeft((ignored, found)) { case ((ignoredSoFar, foundSoFar), (placement, mutations)) =>
      withinSwitchBudget(placement, mutations) match {
        case (_, tooLarge) if tooLarge.isEmpty => (ignoredSoFar, foundSoFar)
        case (kept, tooLarge)                  =>
          (ignoredSoFar ++ tooLarge, kept.fold(foundSoFar - placement)(foundSoFar.updated(placement, _)))
      }
    }
  }

  /** The mutations whose location `scope` includes, or None when it includes none of them */
  private def inScope(
      mutations: Either[IgnoredMutations, Mutations],
      scope: MutationScope
  ): Option[Either[IgnoredMutations, Mutations]] =
    mutations.bitraverse(
      ignored => NonEmptyVector.fromVector(ignored.filter { case (code, _) => scope.includes(code.metadata.location) }),
      found => NonEmptyVector.fromVector(found.filter(code => scope.includes(code.metadata.location)))
    )

  /** Keeps as many mutations as a switch on `placement` can hold within [[MutantCollector.SwitchSizeBudget]], and
    * ignores the rest. Each mutant repeats the whole placed tree, so the switch grows with the size of the tree times
    * the number of mutants
    */
  private def withinSwitchBudget(
      placement: PlaceableTree,
      mutations: Mutations
  ): (Option[Mutations], Vector[IgnoredMutation]) = {
    // The original tree is one copy as well, in the default case
    val mutantsWithinBudget = MutantCollector.SwitchSizeBudget / placement.tree.nodeCount - 1
    val (kept, tooLarge) = mutations.toVector.splitAt(mutantsWithinBudget.max(0))
    (NonEmptyVector.fromVector(kept), tooLarge.map(_ -> (MutationSwitchTooLarge: IgnoredMutationReason)))
  }
}

object MutantCollector {

  /** The most tree nodes, summed over the copies of the placed tree, that one mutation switch holds.
    *
    * A switch is compiled into the method that holds the placed tree, and a JVM method's code is limited to 64 KB. A
    * `Seq` of string literals took 7.4 bytes per node (Scala 3.10), so 8000 nodes stay below the limit; other shapes
    * took 1 to 4 bytes per node. Case class rows that fill in default arguments took 10 to 12 bytes per node (Scala
    * 3.9.0), which the budget does not cover: a switch lifted out of an initializer gives its mutants methods of their
    * own instead (see [[MutantInstrumenter.SplitSwitchAboveNodes]]), but one in a method body can still be too large.
    * Code that a macro or an `inline` method expands can take more.
    */
  val SwitchSizeBudget = 8000
}
