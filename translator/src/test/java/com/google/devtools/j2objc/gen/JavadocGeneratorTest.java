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

  public void testMarkdownBasicDocComments() throws IOException {
    testOnJava23OrAbove(
        () -> {
          String translation =
              translateSourceFile(
                  """
                  /// Class doc for `Test` and [Test].
                  ///
                  /// @param <T> ignored type param
                  class Test<T> {
                    /// Field javadoc.
                    int i;

                    /// Method javadoc.
                    ///
                    /// @param foo Unused.
                    /// @param out Renamed reserved name.
                    /// @return always `false`.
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
              /*!
               @brief Class doc for <code>Test</code> and <code>Test</code>.
               */
              """);
          assertInTranslation(translation, "@brief Field javadoc.");
          assertTranslatedLines(
              translation,
              """
              /*!
               @brief Method javadoc.
               @param foo Unused.
               @param outArg Renamed reserved name.
               @return always <code>false</code>.
               - seealso: #i
               */
              """);
          assertNotInTranslation(translation, "<T>");
          assertNotInTranslation(translation, "use something else");
        });
  }

  public void testMarkdownInlineTagsAndSameLineSentences() throws IOException {
    testOnJava23OrAbove(
        () -> {
          String translation =
              translateSourceFile(
                  """
                  /// First sentence. Second sentence with {@link Test#bar}, {@code x}, and {@literal <T>}.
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
              /*!
               @brief First sentence.
               Second sentence with <code>Test.bar</code>, <code>x</code>, and &lt;T&gt;.
               Adjacent links: <code>Test</code> <code>bar</code> <code>Test</code> <code>bar</code>.
               */
              """);
        });
  }

  public void testMarkdownParagraphsAndFencedCodeBlock() throws IOException {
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
                  class Test {
                    /// ~~~
                    /// int x = 1;
                    /// ~~~
                    void leadingFence() {}
                  }
                  """,
                  "Test",
                  "Test.h");
          assertInTranslation(
              translation,
              """
              /*!
               @brief Summary sentence.
               Second paragraph.
              \s
               @code

               class Foo {
                 int bar;
               }
              @endcode
               */
              """);
          assertInTranslation(
              translation,
              """
              /*!
               @code

               int x = 1;
              @endcode
               */
              """);
        });
  }

  public void testMarkdownEscapingAndBacktickHtmlTags() throws IOException {
    testOnJava23OrAbove(
        () -> {
          String translation =
              translateSourceFile(
                  """
                  /// Matches `foo/*/bar`, `/* block */`, and `/** doc */`, plus *@/.
                  ///
                  /// Use `<pre>`, `<style>`, and `` `nested` `` literally.
                  /// @@NotATag
                  /// //
                  /// //
                  class Test {}
                  """,
                  "Test",
                  "Test.h");
          assertInTranslation(
              translation,
              """
              /*!
               @brief Matches <code>foo/\\*\\/bar</code>, <code>/\\* block *\\/</code>, and <code>/\\** doc *\\/</code>, plus *\\/.
               Use <code>&lt;pre&gt;</code>, <code>&lt;style&gt;</code>, and <code>`nested`</code> literally.
               @@NotATag
               //
               //
               */
              """);
          assertNotInTranslation(translation, "@code");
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
          assertTranslatedLines(
              translation,
              """
              /*!
               @brief A Markdown package doc comment.
               */
              """);
        });
  }
}
