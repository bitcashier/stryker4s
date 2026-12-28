package stryker4s.mutants

import cats.effect.IO
import fs2.io.file.Path
import mutationtesting.MutantResult
import stryker4s.config.Config
import stryker4s.files.GlobFileResolver
import stryker4s.mutants.findmutants.{MutantFinder, MutantMatcherImpl}
import stryker4s.mutants.tree.{InstrumenterOptions, MutantCollector, MutantInstrumenter}
import stryker4s.testkit.{FileUtil, LogMatchers, Stryker4sIOSuite}

/** The mutants `mutate` selects over the fixture project in `mutateRanges/`, through the file resolver and the mutator
  * as a run wires them
  */
class MutateSelectionTest extends Stryker4sIOSuite with LogMatchers {

  val fixtureDir = FileUtil.getResource("mutateRanges")

  def selectedMutants(mutate: Seq[String]): IO[Seq[String]] = {
    implicit val config: Config = Config.default.copy(baseDir = fixtureDir, mutate = mutate)
    val mutator = new Mutator(
      new MutantFinder(),
      new MutantCollector(new TreeTraverserImpl(), new MutantMatcherImpl()),
      new MutantInstrumenter(InstrumenterOptions.testRunner)
    )
    mutator.go(GlobFileResolver.forMutate().files).map { case (ignored, mutated) =>
      val active = mutated.flatMap(file =>
        file.mutants.toVector
          .map(m => describe(file.fileOrigin.toString, m.toMutantResult(mutationtesting.MutantStatus.Pending)))
      )
      val excluded = ignored.toVector.flatMap { case (path, results) => results.map(describe(path.toString, _)) }
      (active ++ excluded).sorted
    }
  }

  private def describe(path: String, mutant: MutantResult): String = {
    val location = mutant.location
    s"${fixtureDir.relativize(Path(path)).toString.replace('\\', '/')} ${location.start.line}:${location.start.column}-" +
      s"${location.end.line}:${location.end.column} ${mutant.mutatorName} ${mutant.replacement} ${mutant.status}"
  }

  // The selection 1.1.2-bitcashier.9 made over the fixture with the default glob, recorded before line ranges existed
  val wholeProject = Seq(
    "src/main/scala/fixture/Account.scala 4:19-4:21 EqualityOperator < Pending",
    "src/main/scala/fixture/Account.scala 4:19-4:21 EqualityOperator == Pending",
    "src/main/scala/fixture/Account.scala 4:19-4:21 EqualityOperator > Pending",
    "src/main/scala/fixture/Account.scala 4:25-4:43 StringLiteral \"\" Pending",
    "src/main/scala/fixture/Account.scala 6:57-6:59 EqualityOperator < Pending",
    "src/main/scala/fixture/Account.scala 6:57-6:59 EqualityOperator == Pending",
    "src/main/scala/fixture/Account.scala 6:57-6:59 EqualityOperator >= Pending",
    "src/main/scala/fixture/Account.scala 6:68-6:70 LogicalOperator || Pending",
    "src/main/scala/fixture/Account.scala 6:78-6:79 EqualityOperator < Pending",
    "src/main/scala/fixture/Account.scala 6:78-6:79 EqualityOperator == Pending",
    "src/main/scala/fixture/Account.scala 6:78-6:79 EqualityOperator >= Pending",
    "src/main/scala/fixture/Account.scala 8:47-8:68 MethodExpression xs.filterNot(_.nonEmpty) Pending",
    "src/main/scala/fixture/Account.scala 8:57-8:67 MethodExpression _.isEmpty Pending",
    "src/main/scala/fixture/Pricing.scala 12:43-12:54 ConditionalExpression false Pending",
    "src/main/scala/fixture/Pricing.scala 12:43-12:54 ConditionalExpression true Pending",
    "src/main/scala/fixture/Pricing.scala 12:50-12:52 EqualityOperator < Pending",
    "src/main/scala/fixture/Pricing.scala 12:50-12:52 EqualityOperator == Pending",
    "src/main/scala/fixture/Pricing.scala 12:50-12:52 EqualityOperator > Pending",
    "src/main/scala/fixture/Pricing.scala 12:56-12:66 StringLiteral \"\" Ignored",
    "src/main/scala/fixture/Pricing.scala 12:72-12:82 StringLiteral \"\" Ignored",
    "src/main/scala/fixture/Pricing.scala 4:28-4:61 ConditionalExpression false Pending",
    "src/main/scala/fixture/Pricing.scala 4:28-4:61 ConditionalExpression true Pending",
    "src/main/scala/fixture/Pricing.scala 4:47-4:60 StringLiteral \"\" Pending",
    "src/main/scala/fixture/Pricing.scala 5:15-5:24 StringLiteral \"\" Pending",
    "src/main/scala/fixture/Pricing.scala 8:16-8:17 EqualityOperator < Pending",
    "src/main/scala/fixture/Pricing.scala 8:16-8:17 EqualityOperator == Pending",
    "src/main/scala/fixture/Pricing.scala 8:16-8:17 EqualityOperator >= Pending",
    "src/main/scala/fixture/Pricing.scala 8:28-8:30 LogicalOperator || Pending",
    "src/main/scala/fixture/Pricing.scala 8:38-8:39 EqualityOperator <= Pending",
    "src/main/scala/fixture/Pricing.scala 8:38-8:39 EqualityOperator == Pending",
    "src/main/scala/fixture/Pricing.scala 8:38-8:39 EqualityOperator > Pending",
    "src/main/scala/fixture/Pricing.scala 8:9-8:44 ConditionalExpression false Pending",
    "src/main/scala/fixture/Pricing.scala 8:9-8:44 ConditionalExpression true Pending"
  )

  test("a glob with no range selects the same mutants as before line ranges existed") {
    selectedMutants(Seq("**/main/scala/**.scala")).assertEquals(wholeProject)
  }
}
