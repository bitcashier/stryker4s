package stryker4s.mutants

import stryker4s.model.FileToMutate
import fansi.Color.*
import fs2.Stream
import stryker4s.config.{Config, ExcludedMutation}
import stryker4s.mutants.findmutants.{MethodBodyMatcher, MutantFinder, MutantMatcherImpl}
import stryker4s.mutants.tree.{InstrumenterOptions, MutantCollector, MutantInstrumenter}
import stryker4s.testkit.{FileUtil, LogMatchers, Stryker4sIOSuite}

import scala.meta.*

class MutatorTest extends Stryker4sIOSuite with LogMatchers {

  implicit val conf: Config = Config.default
  val sut = new Mutator(
    new MutantFinder(),
    new MutantCollector(new TreeTraverserImpl(), new MutantMatcherImpl()),
    new MutantInstrumenter(InstrumenterOptions.testRunner)
  )

  test("run should return a single Tree with changed pattern match") {
    val files = Stream(FileUtil.getResource("scalaFiles/simpleFile.scala"))

    sut.go(files.map(FileToMutate.wholeFile)).asserting { case (_, result) =>
      val expected =
        """object Foo {
          |  def bar = _root_.stryker4s.activeMutation match {
          |    case 0 =>
          |      15 >= 14
          |    case 1 =>
          |      15 < 14
          |    case 2 =>
          |      15 == 14
          |    case _ =>
          |      _root_.stryker4s.coverage.coverMutant(0)
          |      _root_.stryker4s.coverage.coverMutant(1)
          |      _root_.stryker4s.coverage.coverMutant(2)
          |      15 > 14
          |  }
          |  def foobar = _root_.stryker4s.activeMutation match {
          |    case 3 =>
          |      ""
          |    case _ =>
          |      _root_.stryker4s.coverage.coverMutant(3)
          |      s"${bar}foo"
          |  }
          |}""".stripMargin.parse[Source].get

      assertEquals(result.loneElement.mutatedSource, expected)
    }
  }

  test("run at mutation level method should switch each method's body for the defaults of its result type") {
    val methodLevel = new Mutator(
      new MutantFinder(),
      new MutantCollector(new TreeTraverserImpl(), new MethodBodyMatcher()),
      new MutantInstrumenter(InstrumenterOptions.testRunner)
    )
    val files = Stream(FileUtil.getResource("scalaFiles/methodLevelFile.scala"))

    methodLevel.go(files.map(FileToMutate.wholeFile)).asserting { case (ignored, result) =>
      // `bar` declares no result type, so it is skipped (as ignored, which takes the file's first id), and the
      // operators in it are not mutated
      val expected =
        """object Foo {
          |  def isAdult(age: Int): Boolean = _root_.stryker4s.activeMutation match {
          |    case 1 =>
          |      false
          |    case 2 =>
          |      true
          |    case _ =>
          |      _root_.stryker4s.coverage.coverMutant(1)
          |      _root_.stryker4s.coverage.coverMutant(2)
          |      age >= 18
          |  }
          |  def name: String = _root_.stryker4s.activeMutation match {
          |    case 3 =>
          |      ""
          |    case _ =>
          |      _root_.stryker4s.coverage.coverMutant(3)
          |      s"foo"
          |  }
          |  def bar = 15 > 14
          |}""".stripMargin.parse[Source].get

      assertEquals(result.loneElement.mutatedSource, expected)
      assertEquals(ignored.values.flatten.map(_.mutatorName).toSeq, Seq("MethodBody"))
    }
  }

  test("logs should log the amount of mutants found") {
    implicit val conf: Config = Config.default
    def sut = new Mutator(
      new MutantFinder(),
      new MutantCollector(new TreeTraverserImpl, new MutantMatcherImpl),
      new MutantInstrumenter(InstrumenterOptions.testRunner)
    )
    val files = Stream(FileUtil.getResource("scalaFiles/simpleFile.scala"))

    sut.go(files.map(FileToMutate.wholeFile)).asserting { files =>
      val fileOrigin = files._2.loneElement.fileOrigin
      assertLoggedDebug(s"Instrumenting mutations in 2 places for $fileOrigin")
      assertLoggedInfo(s"Found ${Cyan("1")} file(s) to be mutated.")
      assertNotLoggedInfo(s"Found ${Cyan("1")} file(s) to be mutated. Of which")
      assertLoggedInfo(s"${Cyan("4")} mutant(s) generated")
    }
  }

  test("logs should log the amount of excluded mutants") {
    implicit val conf: Config = Config.default.copy(excludedMutations = Seq(ExcludedMutation("EqualityOperator")))
    val sut = new Mutator(
      new MutantFinder(),
      new MutantCollector(new TreeTraverserImpl, new MutantMatcherImpl),
      new MutantInstrumenter(InstrumenterOptions.testRunner)
    )
    val files = Stream(FileUtil.getResource("scalaFiles/simpleFile.scala"))

    sut
      .go(files.map(FileToMutate.wholeFile))
      .assertLoggedInfo(s"Found ${Cyan("1")} file(s) to be mutated.")
      .assertLoggedInfo(s"${Cyan("4")} mutant(s) generated. Of which ${LightRed("3")} mutant(s) are excluded.")
      .assertNotLoggedWarn("Files to be mutated are found, but no mutations were found in those files.")
      .assertNotLoggedWarn("If this is not intended, please check your configuration and try again.")

  }

  test("logs should log a warning if no mutants are found") {
    implicit val conf: Config = Config.default.copy(excludedMutations = Seq(ExcludedMutation("EqualityOperator")))
    val sut = new Mutator(
      new MutantFinder(),
      new MutantCollector(new TreeTraverserImpl, new MutantMatcherImpl),
      new MutantInstrumenter(InstrumenterOptions.testRunner)
    )
    val files = Stream(FileUtil.getResource("fileTests/filledDir/src/main/scala/package/someFile.scala"))

    sut
      .go(files.map(FileToMutate.wholeFile))
      .assertLoggedInfo(s"Found ${Cyan("1")} file(s) to be mutated.")
      .assertLoggedInfo(s"${Cyan("0")} mutant(s) generated.")
      .assertLoggedWarn("Files to be mutated are found, but no mutations were found in those files.")
      .assertLoggedWarn("If this is not intended, please check your configuration and try again.")
  }

  test("logs should log if all mutations are excluded") {
    implicit val conf: Config = Config.default.copy(excludedMutations =
      Seq(ExcludedMutation("EqualityOperator"), ExcludedMutation("StringLiteral"))
    )
    val sut = new Mutator(
      new MutantFinder(),
      new MutantCollector(new TreeTraverserImpl, new MutantMatcherImpl),
      new MutantInstrumenter(InstrumenterOptions.testRunner)
    )
    val files = Stream(FileUtil.getResource("scalaFiles/simpleFile.scala"))

    sut
      .go(files.map(FileToMutate.wholeFile))
      .assertLoggedInfo(s"Found ${Cyan("1")} file(s) to be mutated.")
      .assertLoggedInfo(s"${Cyan("4")} mutant(s) generated. Of which ${LightRed("4")} mutant(s) are excluded.")
      .assertLoggedWarn(
        s"""All found mutations are excluded. Stryker4s will perform a dry-run without actually mutating anything.
           |You can configure the `mutate` or `excluded-mutations` property in your configuration""".stripMargin
      )
      .assertNotLoggedWarn("Files to be mutated are found, but no mutations were found in those files.")
      .assertNotLoggedWarn("If this is not intended, please check your configuration and try again.")
  }
}
