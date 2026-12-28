package stryker4s.mutants.findmutants

import cats.data.NonEmptyVector
import cats.syntax.all.*
import stryker4s.config.{Config, ExcludedMutation}
import stryker4s.model.{MutatedCode, MutationExcluded}
import stryker4s.mutants.tree.{IgnoredMutations, Mutations}
import stryker4s.mutation.Mutation

import scala.annotation.tailrec
import scala.meta.*

/** Whether a mutation is excluded, by the `excluded-mutations` setting or by a `@SuppressWarnings` annotation around
  * it, for every [[MutantMatcher]]
  */
object MutationExclusions {

  /** The mutations, as ignored when their mutation type is excluded around `original` */
  def apply(
      mutations: NonEmptyVector[MutatedCode],
      mutationType: Mutation[?],
      original: Tree
  )(implicit config: Config): Either[IgnoredMutations, Mutations] = {
    if (excludedByConfig(mutationType.mutationName) || excludedByAnnotation(original, mutationType.fullName))
      mutations.tupleRight(MutationExcluded).asLeft
    else
      mutations.asRight
  }

  private def excludedByConfig(mutation: String)(implicit config: Config): Boolean =
    config.excludedMutations.contains(ExcludedMutation(mutation))

  @tailrec
  private def excludedByAnnotation(original: Tree, mutationName: String): Boolean = {
    import stryker4s.extension.TreeExtensions.*
    original.parent match {
      case Some(value) =>
        value.getMods.exists(isSupressWarningsAnnotation(_, mutationName)) || excludedByAnnotation(
          value,
          mutationName
        )
      case None => false
    }
  }

  private def isSupressWarningsAnnotation(mod: Mod, mutationName: String): Boolean = {
    mod match {
      case Mod.Annot(
            Init.After_4_6_0(
              Type.Name("SuppressWarnings"),
              _,
              List(Term.ArgClause(List(Member.Apply(Name("Array"), Term.ArgClause(params, _))), _))
            )
          ) =>
        params.exists {
          case Lit.String(`mutationName`) => true
          case _                          => false
        }
      case _ => false
    }
  }
}
