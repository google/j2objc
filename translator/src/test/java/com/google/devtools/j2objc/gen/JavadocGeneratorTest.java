/*
 * Copyright 2011 Google Inc. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.devtools.j2objc.gen;

import com.google.devtools.j2objc.GenerationTest;
import java.io.IOException;

/**
 * Verifies Javadoc comments are generated in a format compatible
 * with Xcode Quick Help, HeaderDoc and Doxygen.
 *
 * @author Tom Ball
 */
public class JavadocGeneratorTest extends GenerationTest {

  @Override
  protected void setUp() throws IOException {
    super.setUp();
    options.setDocCommentsEnabled(true);
  }

  public void testBasicDocComments() throws IOException {
    String translation =
        translateSourceFile(
            """
            /** Class javadoc for Test. */
            class Test {
              /** Field javadoc. */
              int i;

              /** Method javadoc.
                * @param foo Unused.
                * @return always false.
                */
              boolean test(int foo) {
                return false;
              }
            }
            """,
            "Test",
            "Test.h");
    assertInTranslation(translation, "@brief Class javadoc for Test.");
    assertInTranslation(translation, "@brief Field javadoc.");
    assertTranslatedLines(
        translation,
        """
        @brief Method javadoc.
        @param foo Unused.
        @return always false.
        """);
  }

  public void testLinkTag() throws IOException {
    String translation =
        translateSourceFile(
            """
            /** Class javadoc for {@link Test}. */
            class Test {
              /** See {@link #bar}. */
              void foo() {}

              /** See {@linkplain #bar}. */
              void foo2() {}

              /** See {@link Test#bar(int, double)}. */
              void foo3() {}

              /** See {@link foo.bar.Mumble Mumble}.*/
              void foo4() {}
            }
            """,
            "Test",
            "Test.h");
    assertInTranslation(translation, "@brief Class javadoc for <code>Test</code>.");
    assertInTranslation(translation, "@brief See <code>bar</code>.");
    assertInTranslation(translation, "@brief See bar.");
    assertInTranslation(translation, "@brief See <code>Test.bar(int, double)</code>.");
    assertInTranslation(translation, "@brief See <code>Mumble</code>.");
  }

  public void testLiteralTag() throws IOException {
    String translation =
        translateSourceFile(
            """
            /** Class javadoc for {@literal <Test>}. */
            class Test {}
            """,
            "Test",
            "Test.h");
    assertInTranslation(translation, "@brief Class javadoc for &lt;Test&gt;.");
  }

  // Javadoc supports @param tags on classes, to document type parameters. Since there's
  // no equivalent in Objective C, these tags need to be removed.
  public void testTypeParamTagRemoval() throws IOException {
    String translation =
        translateSourceFile(
            """
            /** Class javadoc for Test.
             * @param <T> the test name
             */
            class Test<T> {
              /** Method javadoc.
               * @param <T> the type to be returned.
               */
              T test() {
                return null;
              }
            }
            """,
            "Test",
            "Test.h");
    assertInTranslation(translation, "@brief Class javadoc for Test.");
    assertInTranslation(translation, "@brief Method javadoc.");
    assertNotInTranslation(translation, "@param");
    assertNotInTranslation(translation, "<T>");
  }

  public void testPreTags() throws IOException {
    // Include two <pre> tags to make sure the second isn't skipped.
    String translation =
        translateSourceFile(
            """
            /** Comment fragment from JSONObject.java.
             * Encodes this object as a compact JSON string, such as:
             * <pre>{"query":"Pizza","locations":[94043,90210]}</pre>
             * or maybe <pre>{"query":"Fuel","locations":[96011]}</pre>
             */
            class Test {}
            """,
            "Test",
            "Test.h");
    assertTranslatedLines(
        translation,
        """
        @brief Comment fragment from JSONObject.java.
        Encodes this object as a compact JSON string, such as:
        @code
        {"query":"Pizza","locations":[94043,90210]}
        @endcode
        or maybe @code
        {"query":"Fuel","locations":[96011]}
        @endcode
        */
        """);
  }

  // Verify that code tags inside of a pre tag are erased.
  public void testPreAndCodeTags() throws IOException {
    String translation =
        translateSourceFile(
            """
            /** Comment fragment from DelayQueue.java.
             * The following code can be used to dump a delay queue into a newly
             * allocated array of {@code Delayed}:
            * <pre> {@code Delayed[] a = q.toArray(new Delayed[0]);}</pre>
            * Note that {@code toArray(new Object[0])} is identical in function to
            * {@code toArray()}.
            */
            class Test {}
            """,
            "Test",
            "Test.h");
    assertTranslatedLines(
        translation,
        """
        @brief Comment fragment from DelayQueue.java.
        The following code can be used to dump a delay queue into a newly
        allocated array of <code>Delayed</code>:
        @code
        Delayed[] a = q.toArray(new Delayed[0]);
        @endcode
        Note that <code>toArray(new Object[0])</code> is identical in function to
        <code>toArray()</code>.
        */
        """);
  }

  // Verify that the @param name text is updated if NameTable renames a parameter.
  public void testReservedParamName() throws IOException {
    String translation =
        translateSourceFile(
            """
            class Test {
              /** Method javadoc.
                * @param out Unused.
                * @param description Unused.
                */
              void test(int out, String description) {}
            }
            """,
            "Test",
            "Test.h");
    assertInTranslation(translation, "@param outArg Unused.");
    assertInTranslation(translation, "@param description_ Unused.");
  }

  // Verify that tags without following text are skipped, such as "@param\n".
  public void testSkipEmptyTags() throws IOException {
    String translation =
        translateSourceFile(
            """
            /** Class javadoc for Test.
             * @see
             * @since
             */
            class Test {
              /** Method javadoc.
                * @param\s
                * @return
                * @throws
                */
              boolean test(int foo) {
                return false;
              }
            }
            """,
            "Test",
            "Test.h");
    assertInTranslation(translation, "@brief Class javadoc for Test.");
    assertNotInTranslation(translation, "@see");
    assertNotInTranslation(translation, "@since");
    assertNotInTranslation(translation, "@param");
    assertNotInTranslation(translation, "@return");
    assertNotInTranslation(translation, "@throws");
  }

  public void testBadPreTag() throws IOException {
    // Closing tag before opening one below.
    String translation =
        translateSourceFile(
            """
            /** Example:
             * </pre>
             * class Foo {
             *   Foo bar;
             * }<pre>
             */
            class Test {}
            """,
            "Test",
            "Test.h");
    assertInTranslation(translation, "@code");
  }

  // Verify that the formatting inside <pre>...</pre> and @{code ...} isn't reformatted.
  public void testPreserveLiteralFormatting() throws IOException {
    // Includes a trailing " *" line to make sure "short" lines are handled correctly.
    String translation =
        translateSourceFile(
            """
            /** Example:
             * <pre>
             * class Foo {
             *   &#64;Property("copy, nonatomic")
             *       protected String bar;
             * }</pre>
             *
             */
            class Test {}
            """,
            "Test",
            "Test.h");
    assertInTranslation(translation, "  &#64;Property(\"copy, nonatomic\")\n");
    assertInTranslation(translation, "      protected String bar;\n");

    // Same test, but without leading '*' in comment lines.
    translation =
        translateSourceFile(
            """
            /** Example:
            <pre>
            class Foo {
              &#64;Property("copy, nonatomic")
                  protected String bar;
            }</pre>
             */
            class Test {}
            """,
            "Test",
            "Test.h");
    assertInTranslation(translation, "  &#64;Property(\"copy, nonatomic\")\n");
    assertInTranslation(translation, "      protected String bar;\n");
  }

  // Verify style tags are skipped, since Quick Help displays them.
  public void testStyleTagsSkipped() throws IOException {
    String translation =
        translateSourceFile(
            """
            /** <h3>Regular expression syntax</h3>
             * <span class="datatable">
             * <style type="text/css">
             * .datatable td { padding-right: 20px; }
             * </style>
             */
            class Test {}
            """,
            "Test",
            "Test.h");
    assertNotInTranslation(translation, "<style");
    assertTranslatedLines(
        translation,
        """
        /*!
        @brief <h3>Regular expression syntax</h3>
        <span class="datatable">
        */
        """);
  }

  public void testSeeTag() throws IOException {
    String translation =
        translateSourceFile(
            """
            /** Class javadoc for Test.
             * @see <a href="http://developers.facebook.com/docs/reference/javascript/FB.init/">FB.init</a>
             */
            class Test {}
            """,
            "Test",
            "Test.h");
    assertInTranslation(translation, "@brief Class javadoc for Test.");
    assertInTranslation(
        translation,
        "- seealso: "
            + "<a href=\"http://developers.facebook.com/docs/reference/javascript/FB.init/\">");
  }

  // Verify that unknown tags are not printed.
  public void testUnknownTag() throws IOException {
    String translation =
        translateSourceFile(
            """
            /** Class javadoc for Test.
             * @jls 11.2 Some JLS reference.
             */
            class Test {}
            """,
            "Test",
            "Test.h");
    assertInTranslation(translation, "@brief Class javadoc for Test.");
    assertNotInTranslation(translation, "11.2 Some JLS reference.");
  }

  // Verify that a preformatted comment is printed with @code and without a @brief description.
  // This avoids a clang -Wdocumentation warning.
  public void testPreformattedComment() throws IOException {
    String translation =
        translateSourceFile(
            """
            /**
             * <pre>
             * class Foo {
             *   Foo bar;
             * }</pre>
             */
            class Test {}
            """,
            "Test",
            "Test.h");
    assertTranslatedLines(
        translation,
        """
        /*!
        @code
        """);
    assertNotInTranslation(translation, "@brief");
  }

  public void testMarkdownDocComments() throws IOException {
    testOnJava23OrAbove(
        () -> {
          String translation =
              translateSourceFile(
                  """
                  /// Class doc for `Test` and [Test].
                  ///
                  /// @param <T> ignored type param
                  class Test<T> {
                    /// Field doc.
                    int i;

                    /// Method doc.
                    ///
                    /// @param foo Unused.
                    /// @param out Renamed reserved name.
                    /// @return always `false`.
                    /// @throws IllegalStateException if called twice.
                    /// @see #i
                    /// @deprecated use something else
                    @Deprecated
                    boolean test(int foo, int out) {
                      return false;
                    }
                  }
                  """,
                  "Test",
                  "Test.h");
          assertTranslatedLines(
              translation,
              """
              /// Class doc for `Test` and `Test`.
              @interface Test : NSObject {
               @public
                /// Field doc.
                int32_t i_;
              }
              """);
          assertTranslatedLines(
              translation,
              """
              /// Method doc.
              ///
              /// - Parameter foo: Unused.
              /// - Parameter outArg: Renamed reserved name.
              /// - Returns: always `false`.
              /// - Throws: `IllegalStateException` if called twice.
              /// - SeeAlso: `i`
              - (bool)testWithInt:(int32_t)foo
              """);
          assertNotInTranslation(translation, "use something else");
          assertNotInTranslation(translation, "/*!");
        });
  }

  public void testMarkdownInlineTags() throws IOException {
    testOnJava23OrAbove(
        () -> {
          String translation =
              translateSourceFile(
                  """
                  /// Uses {@link Test#bar}, {@linkplain #bar bar}, {@code x}, and {@literal <T>}.
                  /// Adjacent links: [Test] [#bar] {@link Test} {@link #bar}.
                  class Test {
                    void bar() {}
                  }
                  """,
                  "Test",
                  "Test.h");
          assertTranslatedLines(
              translation,
              """
              /// Uses `Test.bar`, bar, `x`, and &lt;T&gt;.
              /// Adjacent links: `Test` `bar` `Test` `bar`.
              @interface Test : NSObject
              """);
        });
  }

  public void testMarkdownBlocksAndBlankLines() throws IOException {
    testOnJava23OrAbove(
        () -> {
          String translation =
              translateSourceFile(
                  """
                  /// Summary sentence.
                  ///
                  /// Second paragraph.
                  ///
                  /// ```java
                  /// class Foo {
                  ///   int bar;
                  /// }
                  /// ```
                  ///
                  /// - Bullet item.
                  ///
                  ///     int indented = 1;
                  class Test {
                    /// # Heading
                    ///
                    /// > Quoted text.
                    void foo() {}
                  }
                  """,
                  "Test",
                  "Test.h");
          assertInTranslation(
              translation,
              """
              /// Summary sentence.
              ///
              /// Second paragraph.
              ///
              /// ```java
              /// class Foo {
              ///   int bar;
              /// }
              /// ```
              ///
              /// - Bullet item.
              ///
              ///     int indented = 1;
              @interface Test : NSObject
              """);
          assertInTranslation(
              translation,
              """
              /// # Heading
              ///
              /// > Quoted text.
              - (void)foo;
              """);
        });
  }

  public void testMarkdownEscaping() throws IOException {
    testOnJava23OrAbove(
        () -> {
          String translation =
              translateSourceFile(
                  """
                  /// Matches `foo/*/bar` and `/** doc */`, plus *@/.
                  /// Use `<pre>` and `<style>` literally.
                  /// @@NotATag and email@example.com.
                  /// Ends with an escaped backslash\\\\
                  /// Ends with a hard line break\\
                  class Test {}
                  """,
                  "Test",
                  "Test.h");
          assertInTranslation(
              translation,
              """
              /// Matches `foo/*/bar` and `/** doc */`, plus */.
              /// Use `<pre>` and `<style>` literally.
              /// @@NotATag and email@@example.com.
              /// Ends with an escaped backslash&#92;
              /// Ends with a hard line break&#92;
              @interface Test : NSObject
              """);
        });
  }

  public void testMarkdownMultilineTags() throws IOException {
    testOnJava23OrAbove(
        () -> {
          String translation =
              translateSourceFile(
                  """
                  class Test {
                    /// Uses {@code a
                    /// b} after.
                    ///
                    /// @param foo Uses {@code x} here
                    /// and continues here.
                    void test(int foo) {}
                  }
                  """,
                  "Test",
                  "Test.h");
          assertTranslatedLines(
              translation,
              """
              /// Uses `a
              /// b` after.
              ///
              /// - Parameter foo: Uses `x` here
              ///   and continues here.
              - (void)testWithInt:(int32_t)foo;
              """);
        });
  }

  public void testMarkdownLinksSeeAndReturn() throws IOException {
    testOnJava23OrAbove(
        () -> {
          String translation =
              translateSourceFile(
                  """
                  class Test {
                    /// [Test] starts this comment.
                    /// [#foo] starts this line, unlike [issue #42][Test].
                    /// Then [a link
                    /// label][Test] spans lines.
                    void foo() {}

                    /// {@return the count
                    /// of items} Counts with {@code a``b}, {@code } and:
                    /// {@code x++;
                    /// x++;}
                    ///
                    /// @see #foo the foo method
                    /// @see "A
                    /// book"
                    int count() {
                      return 0;
                    }

                    /// {@code
                    ///   foo();
                    /// }
                    /// Next.
                    void bar() {}
                  }
                  """,
                  "Test",
                  "Test.h");
          assertTranslatedLines(
              translation,
              """
              /// `Test` starts this comment.
              /// `foo` starts this line, unlike issue #42.
              /// Then a link
              /// label spans lines.
              - (void)foo;
              """);
          assertTranslatedLines(
              translation,
              """
              /// Returns the count
              /// of items. Counts with ``` a``b ```,  and:
              /// `x++;
              /// x++;`
              ///
              /// - SeeAlso: `foo` the foo method
              /// - SeeAlso: "A
              ///   book"
              - (int32_t)count;
              """);
          assertTranslatedLines(
              translation,
              """
              /// `  foo();`
              /// Next.
              - (void)bar;
              """);
        });
  }

  public void testMarkdownEmptyAndPlainLineComment() throws IOException {
    testOnJava23OrAbove(
        () -> {
          String translation =
              translateSourceFile(
                  """
                  ///
                  class Test {
                    // Plain comment, not Javadoc.
                    void foo() {}
                  }
                  """,
                  "Test",
                  "Test.h");
          assertNotInTranslation(translation, "///");
          assertNotInTranslation(translation, "Plain comment");
        });
  }

  public void testMarkdownPackageInfoDoc() throws IOException {
    testOnJava23OrAbove(
        () -> {
          addSourcesToSourcepaths();
          String translation =
              translateSourceFile(
                  """
                  /// A Markdown package doc comment.
                  package foo.bar;
                  """,
                  "package-info",
                  "foo/bar/package-info.h");
          assertInTranslation(translation, "/// A Markdown package doc comment.\n");
        });
  }
}
