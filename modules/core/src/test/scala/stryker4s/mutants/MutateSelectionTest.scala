package stryker4s.mutants

import cats.effect.IO
import fs2.io.file.Path
import mutationtesting.MutantResult
import cats.syntax.all.*
import stryker4s.config.{Config, MutateEntry}
import stryker4s.files.GlobMutateFileResolver
import stryker4s.mutants.findmutants.{MutantFinder, MutantMatcherImpl}
import stryker4s.mutants.tree.{InstrumenterOptions, MutantCollector, MutantInstrumenter}
import stryker4s.testkit.{FileUtil, LogMatchers, Stryker4sIOSuite}

/** The mutants `mutate` selects over the fixture project in `mutateRanges/`, through the file resolver and the mutator
  * as a run wires them
  */
class MutateSelectionTest extends Stryker4sIOSuite with LogMatchers {

  val fixtureDir = FileUtil.getResource("mutateRanges")

  def selectedMutants(mutate: Seq[String]): IO[Seq[String]] = {
    val entries = mutate.toList.traverse(MutateEntry.parse(_)).valueOr(fail(_))
    implicit val config: Config = Config.default.copy(baseDir = fixtureDir, mutate = entries)
    val mutator = new Mutator(
      new MutantFinder(),
      new MutantCollector(new TreeTraverserImpl(), new MutantMatcherImpl()),
      new MutantInstrumenter(InstrumenterOptions.testRunner)
    )
    mutator.go(GlobMutateFileResolver().files).map { case (ignored, mutated) =>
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

  private val pricing = "src/main/scala/fixture/Pricing.scala"
  private val account = "src/main/scala/fixture/Account.scala"

  private def onLines(file: String, lines: Int*): Seq[String] =
    wholeProject.filter(m => m.startsWith(s"$file ") && lines.exists(line => m.startsWith(s"$file $line:")))

  test("a range on a file no glob selects mutates only that file, and only the mutants on its lines") {
    selectedMutants(Seq(s"$pricing:7-9")).assertEquals(onLines(pricing, 8))
  }

  test(
    "a range on a file a glob selects too keeps only that file's mutants in the range, and the glob's other files whole"
  ) {
    selectedMutants(Seq("**/main/scala/**.scala", s"$account:6-6"))
      .assertEquals(onLines(account, 6) ++ wholeProject.filter(_.startsWith(s"$pricing ")))
  }

  test("an object's fields, whose mutants are static, are kept by a range over them and dropped by one that is not") {
    selectedMutants(Seq(s"$pricing:4-5")).assertEquals(onLines(pricing, 4, 5)) *>
      selectedMutants(Seq(s"$pricing:7-12"))
        .map(_.filter(m => m.startsWith(s"$pricing 4:") || m.startsWith(s"$pricing 5:")))
        .assertEquals(Seq.empty)
  }

  test(
    "a statement of a class body, whose switch is lifted out of the initializer, is kept or dropped by the same rule"
  ) {
    selectedMutants(Seq(s"$account:4-4")).assertEquals(onLines(account, 4)) *>
      selectedMutants(Seq(s"$account:5-8")).assertEquals(onLines(account, 6, 8))
  }

  test("ignored mutants are kept or dropped by the same rule") {
    selectedMutants(Seq(s"$pricing:12-12")).assertEquals(onLines(pricing, 12)) *>
      selectedMutants(Seq(s"$pricing:1-11")).map(_.filter(_.endsWith(" Ignored"))).assertEquals(Seq.empty)
  }

  test("a range with columns keeps the mutants that overlap it, a mutant reaching into it from outside included") {
    // Columns count from 0, as in Stryker JS: 8:27-8:28 is the `&&` (the report, counting from 1, has it at 8:28-8:30),
    // inside the `if` that spans the whole condition
    selectedMutants(Seq(s"$pricing:8:27-8:28")).assertEquals(
      Seq(
        "src/main/scala/fixture/Pricing.scala 8:28-8:30 LogicalOperator || Pending",
        "src/main/scala/fixture/Pricing.scala 8:9-8:44 ConditionalExpression false Pending",
        "src/main/scala/fixture/Pricing.scala 8:9-8:44 ConditionalExpression true Pending"
      )
    )
  }

  test("two ranges on one file keep the mutants of either") {
    selectedMutants(Seq(s"$pricing:4-4", s"$pricing:12-12")).assertEquals(onLines(pricing, 4, 12))
  }

  test("a `!` glob still leaves out a file a range is given for") {
    selectedMutants(Seq(s"$pricing:4-4", s"!$pricing")).assertEquals(Seq.empty)
  }
}
