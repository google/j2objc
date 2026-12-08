/*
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

import com.google.devtools.j2objc.ast.CompilationUnit;
import com.google.devtools.j2objc.ast.Javadoc;
import com.google.devtools.j2objc.ast.Name;
import com.google.devtools.j2objc.ast.SimpleName;
import com.google.devtools.j2objc.ast.TagElement;
import com.google.devtools.j2objc.ast.TagElement.TagKind;
import com.google.devtools.j2objc.ast.TextElement;
import com.google.devtools.j2objc.ast.TreeNode;
import com.google.devtools.j2objc.ast.TreeUtil;
import com.google.devtools.j2objc.util.ElementUtil;
import com.google.devtools.j2objc.util.NameTable;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.lang.model.element.Element;
import javax.lang.model.element.VariableElement;

/**
 * Generates Javadoc comments.
 *
 * @author Tom Ball, Keith Stanger
 */
public class JavadocGenerator extends AbstractSourceGenerator {

  // True when a <pre> tag is in a Javadoc comment, but not the closing </pre>.
  boolean spanningPreTag = false;

  // True with a <style> tag is in a Javadoc comment, but not the closing </style>.
  boolean spanningStyleTag = false;

  // All escapes are defined at "http://dev.w3.org/html5/html-author/charref".
  private static final Map<Character, String> htmlEntities = new HashMap<>();
  static {
    htmlEntities.put('"',  "&quot;");
    htmlEntities.put('\'', "&apos;");
    htmlEntities.put('<',  "&lt;");
    htmlEntities.put('>',  "&gt;");
    htmlEntities.put('&',  "&amp;");
    htmlEntities.put('@',  "&commat;");
 }

  private JavadocGenerator(SourceBuilder builder) {
    super(builder);
  }

  public static void printDocComment(SourceBuilder builder, Javadoc javadoc) {
    new JavadocGenerator(builder).printDocComment(javadoc);
  }

  public static String toString(Javadoc javadoc) {
    SourceBuilder builder = new SourceBuilder(false);
    printDocComment(builder, javadoc);
    return builder.toString();
  }

  public static String toString(TagElement tag) {
    SourceBuilder builder = new SourceBuilder(false);
    return new JavadocGenerator(builder).printTag(tag);
  }

  private void printDocComment(Javadoc javadoc) {
    if (javadoc == null) {
      return;
    }
    if (javadoc.isMarkdown()) {
      printMarkdownDocComment(javadoc);
    } else {
      printHeaderDocComment(javadoc);
    }
  }

  /** Prints a traditional doc comment as a HeaderDoc comment. */
  private void printHeaderDocComment(Javadoc javadoc) {
    printIndent();

    // Use HeaderDoc doc-comment start, which is compatible with Xcode Quick Help and Doxygen.
    println("/*!");

    List<TagElement> tags = javadoc.getTags();
    for (TagElement tag : tags) {
      if (tag.getTagKind() == TagKind.DESCRIPTION) {
        String description = printTagFragments(tag.getFragments());
        boolean printAsIs = description.startsWith("@code");

        // Extract first sentence from description.
        BreakIterator iterator = BreakIterator.getSentenceInstance(Locale.US);
        iterator.setText(description.toString());
        int start = iterator.first();
        int end = iterator.next();
        if (end != BreakIterator.DONE && !printAsIs) {
          // Print brief tag first, since Quick Help shows it first. This makes the
          // generated source easier to review.
          printDocLine(String.format("@brief %s", description.substring(start, end)).trim());
          String remainder = description.substring(end);
          if (!remainder.isEmpty()) {
            printDocLine(remainder);
          }
        } else {
          printDocLine(description);
        }
      } else {
        String doc = printTag(tag);
        if (!doc.isEmpty()) {
          printDocLine(doc);
        }
      }
    }
    printIndent();
    println(" */");
  }

  private void printDocLine(String line) {
    if (!spanningPreTag) {
      printIndent();
      print(' ');
    }
    println(line);
  }

  /**
   * Prints a Markdown ({@code ///}) doc comment as an Objective-C Markdown doc comment, the format
   * read by Xcode and DocC: the description is copied as is, and block tags become fields such as
   * {@code - Parameter name: description} and {@code - Returns: description}.
   */
  private void printMarkdownDocComment(Javadoc javadoc) {
    String description = "";
    List<String> fields = new ArrayList<>();
    for (TagElement tag : javadoc.getTags()) {
      if (tag.getTagKind() == TagKind.DESCRIPTION) {
        description = printMarkdownFragments(tag.getFragments());
      } else {
        String field = printMarkdownField(tag);
        if (field != null) {
          fields.add(field);
        }
      }
    }
    if (!description.isEmpty() && !fields.isEmpty()) {
      // Separate the fields from the description with a blank line.
      description += "\n\n";
    }
    String comment = description + String.join("\n", fields);
    if (comment.isEmpty()) {
      return;
    }
    for (String line : comment.split("\n", -1)) {
      // A trailing backslash would splice the next line into the comment (even if followed by
      // spaces), so write trailing backslashes as HTML entities, keeping in mind that an escaped
      // backslash ("\\") stands for one backslash.
      Matcher backslashes = TRAILING_BACKSLASHES.matcher(line);
      if (backslashes.find()) {
        line =
            line.substring(0, backslashes.start())
                + "&#92;".repeat((backslashes.group(1).length() + 1) / 2);
      }
      printIndent();
      println(line.isEmpty() ? "///" : "/// " + line);
    }
  }

  private static final Pattern TRAILING_BACKSLASHES = Pattern.compile("(\\\\+)\\s*$");

  /** Returns the Markdown field for a block tag, or null if the tag shouldn't be printed. */
  private String printMarkdownField(TagElement tag) {
    TagKind kind = tag.getTagKind();
    List<TreeNode> fragments = tag.getFragments();
    String name = fragments.isEmpty() ? "" : printMarkdownFragments(fragments.subList(0, 1)).trim();
    boolean isSeeReference = kind == TagKind.SEE && REFERENCE.matcher(name).matches();
    if (!fragments.isEmpty()
        && (kind == TagKind.PARAM || kind == TagKind.THROWS || isSeeReference)) {
      // The first fragment is the parameter name, the exception type or the referenced element.
      fragments = fragments.subList(1, fragments.size());
    }
    // Indent non-blank continuation lines so that they belong to the field.
    String text = printMarkdownFragments(fragments).trim().replaceAll("\n(?=.)", "\n  ");
    String label =
        switch (kind) {
          case PARAM -> name.isEmpty() ? null : "Parameter " + name + ":";
          case RETURN -> "Returns:";
          case SEE -> "SeeAlso:";
          case SINCE -> "Since:";
          case AUTHOR -> "Author:";
          case VERSION -> "Version:";
          case THROWS -> "Throws:";
          // @deprecated is translated as an attribute, and unknown tags are skipped.
          default -> null;
        };
    if (kind == TagKind.THROWS) {
      text = (codeSpan(name) + " " + text).trim();
    } else if (isSeeReference) {
      // The reference can be followed by a label.
      text = (codeSpan(formatReference(name)) + " " + text).trim();
    }
    return label == null || text.isEmpty() ? null : "- " + label + " " + text;
  }

  /**
   * Prints the fragments of a Markdown doc comment, starting a new line for each source line so
   * that blank lines are kept.
   */
  private String printMarkdownFragments(List<TreeNode> fragments) {
    StringBuilder sb = new StringBuilder();
    int lineNo = fragments.isEmpty() ? 0 : fragments.get(0).getLineNumber();
    for (TreeNode fragment : fragments) {
      for (; lineNo < fragment.getLineNumber(); lineNo++) {
        sb.append('\n');
      }
      String text =
          switch (fragment) {
            case TagElement tag -> printMarkdownInlineTag(tag);
            // Escape "@" so that clang doesn't parse it as a documentation command.
            case TextElement textElement -> textElement.getText().replace("@", "@@");
            case SimpleName name
                when name.getElement() != null && ElementUtil.isVariable(name.getElement()) ->
                NameTable.getDocCommentVariableName((VariableElement) name.getElement());
            default -> fragment.toString().trim();
          };
      sb.append(text);
      // An inline tag can span several lines, so continue on its last line.
      lineNo = Math.max(lineNo, endLineNumber(fragment));
    }
    return sb.toString();
  }

  private static int endLineNumber(TreeNode node) {
    CompilationUnit unit = TreeUtil.getCompilationUnit(node);
    return unit == null
        ? node.getLineNumber()
        : unit.getLineNumber(node.getStartPosition() + node.getLength() - 1);
  }

  /** Prints an inline tag of a Markdown doc comment, such as {@code {@link ...}}, as Markdown. */
  private String printMarkdownInlineTag(TagElement tag) {
    String text = printMarkdownFragments(tag.getFragments());
    return switch (tag.getTagKind()) {
      case CODE -> codeSpan(text);
      case LINK -> codeSpan(formatReference(text.trim()));
      case LINKPLAIN -> formatReference(text.trim());
      case LITERAL -> text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
      default -> text;
    };
  }

  // A reference to a program element, such as "Foo", "#bar" or "Foo#bar(int)".
  private static final Pattern REFERENCE = Pattern.compile("[\\w.$#]+(\\([^)]*\\))?");

  /**
   * Formats a reference such as "Foo#bar" as "Foo.bar", and "#bar" as "bar". Other text, such as a
   * link label, is kept as is.
   */
  private static String formatReference(String text) {
    if (!REFERENCE.matcher(text).matches()) {
      return text;
    }
    return (text.startsWith("#") ? text.substring(1) : text).replace('#', '.');
  }

  /** Returns a Markdown code span, delimited by a run of backticks that isn't in the code. */
  private static String codeSpan(String code) {
    if (code.isEmpty()) {
      return "";
    }
    String fence = "`";
    while (code.contains(fence)) {
      fence += "`";
    }
    // Pad code that contains backticks so that they aren't taken as part of the delimiter.
    return fence.length() > 1 ? fence + " " + code + " " + fence : fence + code + fence;
  }

  private String printTag(TagElement tag) {
    TagKind kind = tag.getTagKind();

    // Remove @param tags for parameterized types, such as "@param <T> the type".
    // TODO(tball): update when (if) Xcode supports Objective C type parameter documenting.
    if (kind == TagKind.PARAM && hasTypeParam(tag.getFragments())) {
      return "";
    }

    // Xcode 7 compatible tags.
    if (kind == TagKind.AUTHOR
        || kind == TagKind.EXCEPTION
        || kind == TagKind.PARAM
        || kind == TagKind.RETURN
        || kind == TagKind.SINCE
        || kind == TagKind.THROWS
        || kind == TagKind.VERSION) {
      // Skip
      String comment = printTagFragments(tag.getFragments()).trim();
      return comment.isEmpty() ? "" : String.format("%s %s", kind, comment);
    }

    if (kind == TagKind.DEPRECATED) {
      // Deprecated annotation translated instead.
      return "";
    }

    if (kind == TagKind.SEE) {
      String comment = printTagFragments(tag.getFragments()).trim();
      return comment.isEmpty() ? "" : "- seealso: " + comment;
    }

    if (kind == TagKind.CODE) {
      String text = printTagFragments(tag.getFragments());
      if (spanningPreTag) {
        return text;
      }
      return String.format("<code>%s</code>", text.trim());
    }

    if (kind == TagKind.LINK) {
      return formatLinkTag(tag, "<code>%s</code>");
    }

    if (kind == TagKind.LINKPLAIN) {
      return formatLinkTag(tag, "%s");
    }

    if (kind == TagKind.LITERAL) {
      String text = printTagFragments(tag.getFragments()).trim();
      if (spanningPreTag) {
        return text;
      }
      return escapeHtmlText(text);
    }

    if (kind == TagKind.UNKNOWN) {
      // Skip unknown tags. If --doc-comment-warnings was specified, a warning was
      // already created.
      return "";
    }

    return printTagFragments(tag.getFragments());
  }

  public String formatLinkTag(TagElement tag, String template) {
    String text = printTagFragments(tag.getFragments()).trim();
    // Delete leading '#' characters (method links), and change embedded ones
    // (such as "class#method") to '.'.
    if (text.indexOf('#') == 0) {
      text = text.substring(1);
    }
    text = text.replace('#', '.');

    return String.format(template, text);
  }

  private boolean hasTypeParam(List<TreeNode> fragments) {
    // The format for a @param tag with a type parameter is:
    // [ "<", Name, ">", comment ].
    return fragments.size() >= 3
        && "<".equals(fragments.get(0).toString())
        && (fragments.get(1) instanceof SimpleName)
        && ">".equals(fragments.get(2).toString());
  }

  private String printTagFragments(List<TreeNode> fragments) {
    if (fragments.isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    int lineNo = fragments.get(0).getLineNumber();
    for (TreeNode fragment : fragments) {
      if (fragment.getLineNumber() > lineNo) {
        sb.append("\n ");
        lineNo = fragment.getLineNumber();
      }
      if (fragment instanceof TextElement) {
        if (spanningPreTag) {
          sb.append(getSourceIndent(fragment));
        }
        String text = escapeDocText(((TextElement) fragment).getText());
        sb.append(text);
      } else if (fragment instanceof TagElement) {
        sb.append(printTag((TagElement) fragment));
      } else if (fragment instanceof SimpleName) {
        Element element = ((Name) fragment).getElement();
        if (element != null && ElementUtil.isVariable(element)) {
          sb.append(NameTable.getDocCommentVariableName(((VariableElement) element)));
        } else {
          sb.append(fragment.toString());
        }
      } else {
        sb.append(fragment.toString().trim());
      }
    }
    return sb.toString();
  }

  /**
   * If a string has a <pre> tag, or is continuing one from another
   * tag, convert to @code/@endcode format.
   */
  private String escapeCodeText(String text) {
    String lowerText = text.toLowerCase();
    int preStart = lowerText.indexOf("<pre>");
    int preEnd = lowerText.indexOf("</pre>");
    if (preStart == -1 && preEnd == -1) {
      return text;
    }
    if (preStart >= 0 && preEnd >= 0 && preEnd < preStart) {
      // Bad code formatting, don't try to escape.
      return text;
    }

    // Separately test begin and end tags, to support a span with multiple Javadoc tags.
    StringBuilder sb = new StringBuilder();
    if (preStart > -1 && preEnd > -1) {
      // Both <pre> and </pre> are in the same text segment.
      sb.append(text.substring(0, preStart));
      if (preStart > 0) {
        sb.append('\n');
      }
      sb.append("@code\n");
      sb.append(text.substring(preStart + "<pre>".length(), preEnd));
      sb.append("\n@endcode");
      sb.append(text.substring(preEnd + "</pre>".length()));
    } else if (preStart > -1) {
      // The text has <pre> but not the </pre> should be in a following Javadoc tag.
      sb.append(text.substring(0, preStart));
      if (preStart > 0) {
        sb.append('\n');
      }
      sb.append("@code\n");
      sb.append(text.substring(preStart + "<pre>".length()));
      spanningPreTag = true;
    } else {
      // The text just has a </pre>.
      sb.append("\n@endcode");
      sb.append(text.substring(preEnd + "</pre>".length()));
      spanningPreTag = false;
    }
    return escapeCodeText(sb.toString());  // Allow for multiple <pre> spans in single text element.
  }

  private String escapeDocText(String text) {
    return skipStyleTag(escapeCodeText(text.replace("@", "@@").replace("/*", "/\\*")));
  }

  private String escapeHtmlText(String text) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < text.length(); i++) {
      Character c = text.charAt(i);
      if (htmlEntities.containsKey(c)) {
        sb.append(htmlEntities.get(c));
      } else {
        sb.append(c);
      }
    }
    return sb.toString();
  }

  /**
   * Remove <style> tags and their content, as Quick Help displays them.
   */
  private String skipStyleTag(String text) {
    int start = text.indexOf("<style");  // Leave open as it has attributes.
    int end = text.indexOf("</style>");
    if (start == -1 && end == -1) {
      return spanningStyleTag ? "" : text;
    }
    if (start > -1 && end == -1) {
      spanningStyleTag = true;
      return text.substring(0, start);
    }
    if (start == -1 && end > -1) {
      spanningStyleTag = false;
      return text.substring(end + 8); // "</style>".length
    }
    return text.substring(0, start) + text.substring(end + 8);
  }

  /**
   * Fetch the leading whitespace from the comment line. Since the JDT
   * strips leading and trailing whitespace from lines, the original
   * source is fetched and is walked backwards from the fragment's start
   * until the previous new line, then moved forward if there is a leading
   * "* ".
   */
  private String getSourceIndent(TreeNode fragment) {
    int index = fragment.getStartPosition();
    if (index < 1) {
      return "";
    }
    TreeNode node = fragment.getParent();
    while (node != null && node.getKind() != TreeNode.Kind.COMPILATION_UNIT) {
      node = node.getParent();
    }
    if (node instanceof CompilationUnit) {
      String source = ((CompilationUnit) node).getSource();
      int i = index - 1;
      char c;
      while (i >= 0 && (c = source.charAt(i)) != '\n') {
        if (c != '*' && !Character.isWhitespace(c)) {
          // Pre tag embedded in other text, so no indent.
          return "";
        }
        --i;
      }
      String lineStart = source.substring(i + 1, index);
      i = lineStart.indexOf('*');
      if (i == -1) {
        return lineStart;
      }
      // Indent could end with '*' instead of "* ", if there's no text after it.
      return (++i + 1) < lineStart.length() ? lineStart.substring(i + 1) : lineStart.substring(i);
    }
    return "";
  }
}
