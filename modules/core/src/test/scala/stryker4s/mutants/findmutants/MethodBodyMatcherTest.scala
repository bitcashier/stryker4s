package stryker4s.mutants.findmutants

import stryker4s.model.MutationScope
import stryker4s.config.Config
import stryker4s.extension.TreeExtensions.PrintExtension
import stryker4s.model.{
  BodyIsTheDefault,
  IgnoredMutationReason,
  InlineDefinition,
  MutationExcluded,
  NoDeclaredResultType,
  NoDefaultForResultType
}
import stryker4s.mutants.TreeTraverserImpl
import stryker4s.mutants.tree.MutantCollector
import stryker4s.testkit.Stryker4sSuite

import scala.meta.*

class MethodBodyMatcherTest extends Stryker4sSuite {

  implicit val config: Config = Config.default

  private val collector = new MutantCollector(new TreeTraverserImpl(), new MethodBodyMatcher())

  /** Each mutant's replacement and the method it replaces the body of (from its description), in source order */
  private def replacementsIn(source: String): Seq[(String, String)] = {
    val (_, found) = collector(source.parseSource, MutationScope.WholeFile)
    found.values.toSeq
      .flatMap(_.toVector)
      .sortBy(m => (m.metadata.location.start.line, m.metadata.replacement))
      .map(m => methodName(m.metadata.description) -> m.metadata.replacement)
  }

  private def skippedIn(source: String): Seq[(String, IgnoredMutationReason)] = {
    val (ignored, _) = collector(source.parseSource, MutationScope.WholeFile)
    ignored.map { case (m, reason) => methodName(m.metadata.description) -> reason }
  }

  private def methodName(description: Option[String]): String =
    "`([^`]+)`".r.findAllMatchIn(description.value).toSeq(1).group(1)

  test("replaces each method's body by the default of its declared result type") {
    val source = """object Foo {
                   |  def run(): Unit = println("run")
                   |  def count: Int = items.size
                   |  def total: Long = items.map(_.amount).sum
                   |  def ratio: Double = 1.5
                   |  def amount: BigDecimal = BigDecimal("1.5")
                   |  def name: String = s"foo-$id"
                   |  def first: Option[Item] = items.headOption
                   |  def all: List[Item] = items.toList
                   |  def byId: Map[String, Item] = items.map(i => i.id -> i).toMap
                   |  def ids: scala.collection.immutable.Set[String] = items.map(_.id).toSet
                   |}""".stripMargin

    assertEquals(
      replacementsIn(source),
      Seq(
        "run" -> "()",
        "count" -> "0",
        "total" -> "0",
        "ratio" -> "0",
        "amount" -> "BigDecimal(0)",
        "name" -> "\"\"",
        "first" -> "None",
        "all" -> "Nil",
        "byId" -> "Map.empty",
        "ids" -> "scala.collection.immutable.Set.empty"
      )
    )
  }

  test("replaces a Boolean method's body by false and by true, two mutants") {
    assertEquals(
      replacementsIn("object Foo { def isAdult(age: Int): Boolean = age >= 18 }"),
      Seq("isAdult" -> "false", "isAdult" -> "true")
    )
  }

  test("returns the parameter of the result type when that type has no default") {
    assertEquals(
      replacementsIn("object Foo { def normalized[A](value: A, other: Int): A = transform(value) }"),
      Seq("normalized" -> "value")
    )
  }

  test("puts the mutants on the method's body") {
    val (_, found) = collector("object Foo { def count: Int = items.size }".parseSource, MutationScope.WholeFile)
    val (placement, mutations) = found.loneElement
    assertEquals(placement.tree.syntaxFor(config.scalaDialect), "items.size")
    assertEquals(mutations.toVector.map(_.mutatedStatement.syntaxFor(config.scalaDialect)), Vector("0"))
    assertEquals(mutations.toVector.map(_.metadata.mutatorName), Vector("MethodBody"))
  }

  test("makes no operator mutants") {
    // `>=`, `&&` and the string would each have operator mutants
    val (ignored, found) =
      collector(
        "object Foo { def check(age: Int): Unit = if (age >= 18 && ok) println(\"x\") }".parseSource,
        MutationScope.WholeFile
      )
    assertEquals(ignored, Vector.empty)
    assertEquals(found.values.toSeq.flatMap(_.toVector).map(_.metadata.replacement), Seq("()"))
  }

  test("skips and reports a method with no declared result type, or no default for it") {
    val source = """object Foo {
                   |  def inferred = items.size
                   |  def effect: IO[Unit] = IO.println("x")
                   |  def either: Either[String, Int] = Right(1)
                   |  def wrapped(value: Int): Item = Item(value)
                   |}""".stripMargin

    assertSameElements(
      skippedIn(source),
      Vector(
        "inferred" -> NoDeclaredResultType,
        "effect" -> NoDefaultForResultType("IO[Unit]"),
        "either" -> NoDefaultForResultType("Either[String, Int]"),
        "wrapped" -> NoDefaultForResultType("Item")
      )
    )
    assertEquals(replacementsIn(source), Seq.empty)
  }

  test("skips a method whose body already is the default, and keeps the other Boolean default") {
    val source = """object Foo {
                   |  def none: Option[Int] = None
                   |  def noop(): Unit = {}
                   |  def zero: Int = 0
                   |  def never: Boolean = false
                   |}""".stripMargin

    assertSameElements(
      skippedIn(source),
      Vector("none" -> BodyIsTheDefault, "noop" -> BodyIsTheDefault, "zero" -> BodyIsTheDefault)
    )
    assertEquals(replacementsIn(source), Seq("never" -> "true"))
  }

  test("reports an inline method as ignored, as the operator level does") {
    implicit val dialect: Dialect = dialects.Scala3
    val tree = "object Foo:\n  inline def count: Int = items.size\n".parse[Source].get
    val (ignored, found) = collector(tree, MutationScope.WholeFile)
    assertEquals(found.size, 0)
    assertEquals(ignored.map(_._2), Vector(InlineDefinition: IgnoredMutationReason))
  }

  test("a method annotated to suppress MethodBody is reported as excluded") {
    val source = """object Foo {
                   |  @SuppressWarnings(Array("stryker4s.mutation.MethodBody"))
                   |  def count: Int = items.size
                   |}""".stripMargin
    assertEquals(skippedIn(source), Vector("count" -> MutationExcluded))
  }

  test("a nested method gets a mutant of its own") {
    val source = """object Foo {
                   |  def outer(xs: List[Int]): Int = {
                   |    def inner(x: Int): Boolean = x > 0
                   |    xs.count(inner)
                   |  }
                   |}""".stripMargin
    assertEquals(replacementsIn(source), Seq("outer" -> "0", "inner" -> "false", "inner" -> "true"))
  }
}
