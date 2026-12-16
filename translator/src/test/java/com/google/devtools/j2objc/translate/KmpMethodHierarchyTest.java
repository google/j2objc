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

package com.google.devtools.j2objc.translate;

import static com.google.common.truth.Truth.assertThat;

import com.google.common.collect.ImmutableList;
import com.google.devtools.j2objc.GenerationTest;
import com.google.devtools.j2objc.ast.CompilationUnit;
import com.google.devtools.j2objc.ast.TypeDeclaration;
import com.google.devtools.j2objc.translate.KmpMethodHierarchy.ConcreteKmpOwner;
import com.google.devtools.j2objc.translate.KmpMethodHierarchy.TypeMethods;
import com.google.devtools.j2objc.types.ExecutablePair;
import com.google.devtools.j2objc.util.ElementUtil;
import com.google.devtools.j2objc.util.TypeUtil;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

/** Unit tests for {@link KmpMethodHierarchy}. */
public class KmpMethodHierarchyTest extends GenerationTest {

  @Override
  public void setUp() throws IOException {
    super.setUp();
    addSourceFile("public class DummyAdapter {}", "DummyAdapter.java");
    addSourceFile("package adapter; public class DummyAdapter {}", "adapter/DummyAdapter.java");
  }

  private void addPkg1Base() throws IOException {
    addSourceFile(
        """
        package pkg1;
        import adapter.DummyAdapter;
        import com.google.j2objc.annotations.ObjectiveCKmpMethod;
        import java.util.List;
        public class Base {
          @ObjectiveCKmpMethod(selector = "foo:", adapter = DummyAdapter.class)
          void foo(List<String> items) {}
        }
        """,
        "pkg1/Base.java");
  }

  private KmpMethodHierarchy createHierarchy(CompilationUnit unit) {
    return new KmpMethodHierarchy(unit.getEnv().typeUtil(), unit.getEnv().elementUtil());
  }

  private static TypeElement findType(CompilationUnit unit, String simpleName) {
    for (var typeDecl : unit.getTypes()) {
      if (typeDecl instanceof TypeDeclaration td
          && td.getTypeElement().getSimpleName().contentEquals(simpleName)) {
        return td.getTypeElement();
      }
    }
    throw new AssertionError("Type not found: " + simpleName);
  }

  private static ExecutableElement findMethod(TypeElement type, String methodName) {
    List<ExecutableElement> matches = new ArrayList<>();
    for (ExecutableElement elem : ElementUtil.getExecutables(type)) {
      if (ElementUtil.getName(elem).equals(methodName)) {
        matches.add(elem);
      }
    }
    if (matches.isEmpty()) {
      throw new AssertionError("Method not found: " + methodName + " in " + type);
    }
    if (matches.size() > 1) {
      throw new AssertionError(
          "Multiple overloads found for " + methodName + " in " + type + ": " + matches);
    }
    return matches.get(0);
  }

  public void testGetTypeMethods_distinguishesOverloadsAndErasesTypeVariables() {
    CompilationUnit unit =
        compileType(
            "Sample",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;
            import java.util.List;

            public class Sample<T, U extends Number> {
              @ObjectiveCKmpMethod(selector = "fooString:", adapter = DummyAdapter.class)
              public void foo(String s) {}

              @ObjectiveCKmpMethod(selector = "fooList:", adapter = DummyAdapter.class)
              public void foo(List<T> items) {}

              public void bar(T value) {}

              public void baz(U num) {}

              public void qux(int count, String[] names) {}
            }
            """);
    TypeMethods resolved = createHierarchy(unit).getTypeMethods(findType(unit, "Sample"));

    assertThat(resolved.allMethods().keySet())
        .containsAtLeast(
            "foo(Ljava/lang/String;)",
            "foo(Ljava/util/List;)",
            "bar(Ljava/lang/Object;)",
            "baz(Ljava/lang/Number;)",
            "qux(I[Ljava/lang/String;)");
    assertThat(resolved.annotatedSignatures().keySet())
        .containsExactly("foo(Ljava/lang/String;)", "foo(Ljava/util/List;)");
  }

  public void testGetTypeMethods_prefersClassImplementationOverInterfaces() {
    CompilationUnit unit =
        compileType(
            "Child",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;

            interface AnnotatedIface {
              @ObjectiveCKmpMethod(selector = "run", adapter = DummyAdapter.class)
              void run();
            }

            class ConcreteBase implements AnnotatedIface {
              @Override
              public void run() {}
            }

            interface SubIface extends AnnotatedIface {}

            public class Child extends ConcreteBase implements SubIface {}
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    TypeElement concreteBase = findType(unit, "ConcreteBase");
    TypeElement child = findType(unit, "Child");

    for (TypeElement type : ImmutableList.of(concreteBase, child)) {
      TypeMethods resolved = hierarchy.getTypeMethods(type);
      assertThat(resolved.annotatedSignatures()).containsKey("run()");
      assertThat(ElementUtil.getDeclaringClass(resolved.allMethods().get("run()").element()))
          .isEqualTo(concreteBase);
    }
  }

  public void testGetTypeMethods_substitutesGenericParameterAndReturnTypes() {
    CompilationUnit unit =
        compileType(
            "StringChannel",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;

            interface GenericChannel<T> {
              @ObjectiveCKmpMethod(selector = "exchange:", adapter = DummyAdapter.class)
              T exchange(T item);
            }

            public abstract class StringChannel implements GenericChannel<String> {}
            """);
    TypeMethods resolved = createHierarchy(unit).getTypeMethods(findType(unit, "StringChannel"));

    String sig = "exchange(Ljava/lang/String;)";
    assertThat(resolved.annotatedSignatures()).containsKey(sig);
    ExecutablePair resolvedMethod = resolved.allMethods().get(sig);
    assertThat(resolvedMethod).isNotNull();
    TypeUtil typeUtil = unit.getEnv().typeUtil();
    TypeMirror stringType = typeUtil.getJavaString().asType();
    assertThat(resolvedMethod.type().getParameterTypes()).hasSize(1);
    assertThat(typeUtil.isSameType(resolvedMethod.type().getParameterTypes().get(0), stringType))
        .isTrue();
    assertThat(typeUtil.isSameType(resolvedMethod.type().getReturnType(), stringType)).isTrue();
  }

  public void testGetTypeMethods_deduplicatesDiamondInterfaces() {
    CompilationUnit unit =
        compileType(
            "LeafIface",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;

            interface BaseIface {
              @ObjectiveCKmpMethod(selector = "ping", adapter = DummyAdapter.class)
              void ping();
            }

            interface LeftIface extends BaseIface {}

            interface RightIface extends BaseIface {}

            public interface LeafIface extends LeftIface, RightIface {}
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    ExecutableElement basePing = findMethod(findType(unit, "BaseIface"), "ping");
    TypeMethods resolved = hierarchy.getTypeMethods(findType(unit, "LeafIface"));

    assertThat(resolved.annotatedSignatures()).containsKey("ping()");
    assertThat(resolved.allMethods().get("ping()").element()).isEqualTo(basePing);
  }

  public void testGetSupertypeHierarchy_resolvesDirectAndTransitiveAnnotatedAncestors() {
    CompilationUnit unit =
        compileType(
            "Child",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;

            abstract class GrandParent {
              @ObjectiveCKmpMethod(selector = "work", adapter = DummyAdapter.class)
              public abstract void work();
            }

            abstract class MidParent extends GrandParent {}

            public class Child extends MidParent {
              @Override
              public void work() {}
            }
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    TypeElement grandParent = findType(unit, "GrandParent");
    TypeElement midParent = findType(unit, "MidParent");
    TypeElement child = findType(unit, "Child");

    TypeMethods childSuper = hierarchy.getSupertypeHierarchy(child, "work()");
    assertThat(childSuper).isNotNull();
    assertThat(childSuper.typeElement()).isEqualTo(midParent);
    assertThat(childSuper.annotatedSignatures()).containsKey("work()");

    TypeMethods midSuper = hierarchy.getSupertypeHierarchy(midParent, "work()");
    assertThat(midSuper).isNotNull();
    assertThat(midSuper.typeElement()).isEqualTo(grandParent);
    assertThat(hierarchy.getSupertypeHierarchy(grandParent, "work()")).isNull();
  }

  public void testGetSupertypeHierarchy_skipsUnannotatedSuperclassToFindAnnotatedInterface() {
    CompilationUnit unit =
        compileType(
            "Impl",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;

            class UnannotatedBase {
              public void work() {}
            }

            interface AnnotatedIface {
              @ObjectiveCKmpMethod(selector = "work", adapter = DummyAdapter.class)
              void work();
            }

            public class Impl extends UnannotatedBase implements AnnotatedIface {
              @Override
              public void work() {}
            }
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    TypeMethods superMethods = hierarchy.getSupertypeHierarchy(findType(unit, "Impl"), "work()");

    assertThat(superMethods).isNotNull();
    assertThat(superMethods.typeElement()).isEqualTo(findType(unit, "AnnotatedIface"));
  }

  public void testFindInterfaceMethodRequiringDispatch_resolvesDirectInheritedAndNearest() {
    CompilationUnit unit =
        compileType(
            "LeafIface",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;
            import java.util.List;

            interface BaseIface {
              @ObjectiveCKmpMethod(
                  selector = "send:",
                  adapter = DummyAdapter.class,
                  swiftName = "baseSend(_:)")
              void send(List<String> items);
            }

            interface UnannotatedSubIface extends BaseIface {
              @Override
              void send(List<String> items);
            }

            interface MidIface extends BaseIface {
              @ObjectiveCKmpMethod(
                  selector = "send:",
                  adapter = DummyAdapter.class,
                  swiftName = "midSend(_:)")
              @Override
              void send(List<String> items);
            }

            public interface LeafIface extends MidIface {
              @Override
              void send(List<String> items);
            }
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    ExecutableElement baseSend = findMethod(findType(unit, "BaseIface"), "send");
    ExecutableElement unannotatedSubSend =
        findMethod(findType(unit, "UnannotatedSubIface"), "send");
    ExecutableElement midSend = findMethod(findType(unit, "MidIface"), "send");
    ExecutableElement leafSend = findMethod(findType(unit, "LeafIface"), "send");

    assertThat(hierarchy.getTypeMethods(findType(unit, "LeafIface")).conflictedSignatures())
        .isEmpty();
    assertThat(hierarchy.findInterfaceMethodRequiringDispatch(baseSend)).isEqualTo(baseSend);
    assertThat(hierarchy.findInterfaceMethodRequiringDispatch(unannotatedSubSend))
        .isEqualTo(baseSend);
    assertThat(hierarchy.findInterfaceMethodRequiringDispatch(leafSend)).isEqualTo(midSend);
  }

  public void testFindInterfaceMethodRequiringDispatch_returnsNullForNonDispatchableElements() {
    CompilationUnit unit =
        compileType(
            "ConcreteImpl",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;

            interface BaseIface {
              @ObjectiveCKmpMethod(selector = "send", adapter = DummyAdapter.class)
              void send();

              @ObjectiveCKmpMethod(selector = "make", adapter = DummyAdapter.class)
              static void staticHelper() {}

              void plain();
            }

            public class ConcreteImpl implements BaseIface {
              public ConcreteImpl() {}

              @Override
              public void send() {}

              @Override
              public void plain() {}
            }
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    TypeElement baseIface = findType(unit, "BaseIface");
    TypeElement concreteImpl = findType(unit, "ConcreteImpl");
    ExecutableElement ctor = ElementUtil.getConstructors(concreteImpl).iterator().next();

    assertThat(hierarchy.findInterfaceMethodRequiringDispatch(null)).isNull();
    assertThat(hierarchy.findInterfaceMethodRequiringDispatch(ctor)).isNull();
    assertThat(hierarchy.findInterfaceMethodRequiringDispatch(findMethod(baseIface, "staticHelper")))
        .isNull();
    assertThat(hierarchy.findInterfaceMethodRequiringDispatch(findMethod(baseIface, "plain")))
        .isNull();
    assertThat(hierarchy.findInterfaceMethodRequiringDispatch(findMethod(concreteImpl, "send")))
        .isNull();
  }

  public void testGetTypeMethods_crossPackagePackagePrivateNotInherited() throws IOException {
    addPkg1Base();
    CompilationUnit unit =
        compileType(
            "pkg2.RedeclaringSub",
            """
            package pkg2;
            import adapter.DummyAdapter;
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;
            import java.util.List;
            import pkg1.Base;

            class EmptySub extends Base {}

            class AnnotatedSub extends Base {
              @ObjectiveCKmpMethod(selector = "foo:", adapter = DummyAdapter.class)
              public void foo(List<String> items) {}
            }

            public class RedeclaringSub extends Base {
              void foo(List<String> items) {}
            }
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    String sig = "foo(Ljava/util/List;)";

    TypeMethods emptyResolved = hierarchy.getTypeMethods(findType(unit, "EmptySub"));
    assertThat(emptyResolved.annotatedSignatures()).isEmpty();
    assertThat(emptyResolved.allMethods().keySet()).doesNotContain(sig);

    TypeElement annotatedSub = findType(unit, "AnnotatedSub");
    assertThat(hierarchy.getTypeMethods(annotatedSub).conflictedSignatures()).isEmpty();
    assertThat(hierarchy.findConcreteKmpOwner(annotatedSub, sig).ownerType())
        .isEqualTo(annotatedSub);

    TypeElement redeclaringSub = findType(unit, "RedeclaringSub");
    TypeMethods redeclaringResolved = hierarchy.getTypeMethods(redeclaringSub);
    assertThat(redeclaringResolved.annotatedSignatures()).isEmpty();
    assertThat(ElementUtil.getDeclaringClass(redeclaringResolved.allMethods().get(sig).element()))
        .isEqualTo(redeclaringSub);
  }

  public void testGetTypeMethods_packagePrivateBrokenByForeignMidNotInherited() throws IOException {
    addPkg1Base();
    addSourceFile(
        """
        package pkg2;
        import pkg1.Base;
        public class Mid extends Base {}
        """,
        "pkg2/Mid.java");
    CompilationUnit unit =
        compileType(
            "pkg1.RedeclaringSub",
            """
            package pkg1;
            import java.util.List;
            import pkg2.Mid;

            class EmptySub extends Mid {}

            public class RedeclaringSub extends Mid {
              void foo(List<String> items) {}
            }
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    String sig = "foo(Ljava/util/List;)";

    TypeMethods emptyResolved = hierarchy.getTypeMethods(findType(unit, "EmptySub"));
    assertThat(emptyResolved.annotatedSignatures()).isEmpty();
    assertThat(emptyResolved.allMethods().keySet()).doesNotContain(sig);

    TypeElement redeclaringSub = findType(unit, "RedeclaringSub");
    assertThat(hierarchy.getTypeMethods(redeclaringSub).annotatedSignatures()).isEmpty();
    assertThat(hierarchy.getSupertypeHierarchy(redeclaringSub, sig)).isNull();
  }

  public void testGetTypeMethods_packagePrivateWidenedAcrossSamePackageMidIsInherited()
      throws IOException {
    addPkg1Base();
    addSourceFile(
        """
        package pkg1;
        import java.util.List;
        public class WideningMid extends Base {
          @Override
          protected void foo(List<String> items) {}
        }
        """,
        "pkg1/WideningMid.java");
    CompilationUnit unit =
        compileType(
            "pkg2.OverridingSub",
            """
            package pkg2;
            import java.util.List;
            import pkg1.WideningMid;

            class InheritingSub extends WideningMid {}

            public class OverridingSub extends WideningMid {
              @Override
              public void foo(List<String> items) {}
            }
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    String sig = "foo(Ljava/util/List;)";

    TypeMethods inheritingResolved = hierarchy.getTypeMethods(findType(unit, "InheritingSub"));
    assertThat(inheritingResolved.annotatedSignatures()).containsKey(sig);
    assertThat(
            ElementUtil.getDeclaringClass(inheritingResolved.allMethods().get(sig).element())
                .getQualifiedName()
                .toString())
        .isEqualTo("pkg1.WideningMid");

    TypeElement overridingSub = findType(unit, "OverridingSub");
    TypeMethods overridingResolved = hierarchy.getTypeMethods(overridingSub);
    assertThat(overridingResolved.annotatedSignatures()).containsKey(sig);
    assertThat(ElementUtil.getDeclaringClass(overridingResolved.allMethods().get(sig).element()))
        .isEqualTo(overridingSub);
  }

  public void testGetTypeMethods_subinterfaceAnnotationOverridesSuperinterfaceAnnotation() {
    CompilationUnit unit =
        compileType(
            "ForwardDiamond",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;
            import java.util.List;

            interface SuperI {
              @ObjectiveCKmpMethod(
                  selector = "handle:",
                  adapter = DummyAdapter.class,
                  swiftName = "superHandle(_:)")
              default void handle(List<String> items) {}
            }

            interface SubI extends SuperI {
              @ObjectiveCKmpMethod(
                  selector = "handle:",
                  adapter = DummyAdapter.class,
                  swiftName = "subHandle(_:)")
              @Override
              default void handle(List<String> items) {}
            }

            class UnannotatedBase {
              public void handle(List<String> items) {}
            }

            public class ForwardDiamond extends UnannotatedBase implements SuperI, SubI {}

            class ReverseDiamond extends UnannotatedBase implements SubI, SuperI {}
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    String sig = "handle(Ljava/util/List;)";
    ExecutableElement subHandle = findMethod(findType(unit, "SubI"), "handle");

    for (String className : ImmutableList.of("ForwardDiamond", "ReverseDiamond")) {
      TypeMethods resolved = hierarchy.getTypeMethods(findType(unit, className));
      assertThat(resolved.conflictedSignatures()).isEmpty();
      assertThat(
              ElementUtil.getAnnotationValue(resolved.annotatedSignatures().get(sig), "swiftName"))
          .isEqualTo("subHandle(_:)");
      assertThat(resolved.annotatedMethods().get(sig)).isEqualTo(subHandle);
    }
  }

  public void testGetTypeMethods_subinterfaceDefaultOverrideTakesPrecedence() {
    CompilationUnit unit =
        compileType(
            "Diamond",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;
            import java.util.List;

            interface SuperI {
              @ObjectiveCKmpMethod(selector = "handle:", adapter = DummyAdapter.class)
              default void handle(List<String> items) {}
            }

            interface SubI extends SuperI {
              @Override
              default void handle(List<String> items) {}
            }

            public class Diamond implements SuperI, SubI {}
            """);
    TypeMethods resolved = createHierarchy(unit).getTypeMethods(findType(unit, "Diamond"));

    String sig = "handle(Ljava/util/List;)";
    assertThat(resolved.annotatedSignatures()).containsKey(sig);
    assertThat(ElementUtil.getDeclaringClass(resolved.allMethods().get(sig).element()))
        .isEqualTo(findType(unit, "SubI"));
  }

  public void testGetTypeMethods_cachesPerTypeAndIsolatesGenericInstantiations() {
    CompilationUnit unit =
        compileType(
            "GenericSample",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;

            interface GenericBox<T> {
              @ObjectiveCKmpMethod(selector = "unwrap", adapter = DummyAdapter.class)
              T unwrap();
            }

            abstract class StringBox implements GenericBox<String> {}
            abstract class IntBox implements GenericBox<Integer> {}
            public class GenericSample {}
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    TypeUtil typeUtil = unit.getEnv().typeUtil();
    TypeElement stringBox = findType(unit, "StringBox");
    TypeElement intBox = findType(unit, "IntBox");
    TypeElement genericBox = findType(unit, "GenericBox");

    // Repeated calls on the same TypeElement return the cached instance.
    assertThat(hierarchy.getTypeMethods(stringBox))
        .isSameInstanceAs(hierarchy.getTypeMethods(stringBox));

    // Separate parameterized supertypes must not overwrite each other's cache entries.
    TypeMethods stringIfaceMethods = hierarchy.getSupertypeHierarchy(stringBox, "unwrap()");
    TypeMethods intIfaceMethods = hierarchy.getSupertypeHierarchy(intBox, "unwrap()");

    assertThat(stringIfaceMethods).isNotNull();
    assertThat(intIfaceMethods).isNotNull();
    assertThat(hierarchy.getSupertypeHierarchy(stringBox, "unwrap()"))
        .isSameInstanceAs(stringIfaceMethods);
    assertThat(stringIfaceMethods.typeElement()).isEqualTo(genericBox);
    assertThat(intIfaceMethods.typeElement()).isEqualTo(genericBox);
    assertThat(
            typeUtil.isSameType(
                stringIfaceMethods.allMethods().get("unwrap()").type().getReturnType(),
                typeUtil.getJavaString().asType()))
        .isTrue();
    assertThat(
            typeUtil.isSameType(
                intIfaceMethods.allMethods().get("unwrap()").type().getReturnType(),
                typeUtil.resolveJavaType("java.lang.Integer").asType()))
        .isTrue();
  }

  public void testFindConcreteKmpOwner_classChainAndAbstractAncestors() {
    CompilationUnit unit =
        compileType(
            "OverridingSub",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;

            abstract class AbstractBase {
              @ObjectiveCKmpMethod(selector = "work", adapter = DummyAdapter.class)
              public abstract void work();
            }

            class ConcreteBase extends AbstractBase {
              @Override
              public void work() {}
            }

            class SilentMid extends ConcreteBase {}

            public class OverridingSub extends SilentMid {
              @Override
              public void work() {}
            }
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    TypeElement abstractBase = findType(unit, "AbstractBase");
    TypeElement concreteBase = findType(unit, "ConcreteBase");
    TypeElement silentMid = findType(unit, "SilentMid");
    TypeElement overridingSub = findType(unit, "OverridingSub");

    assertThat(hierarchy.findConcreteKmpOwner(abstractBase, "work()")).isNull();

    ConcreteKmpOwner baseOwner = hierarchy.findConcreteKmpOwner(concreteBase, "work()");
    assertThat(baseOwner).isNotNull();
    assertThat(baseOwner.ownerType()).isEqualTo(concreteBase);

    ConcreteKmpOwner midOwner = hierarchy.findConcreteKmpOwner(silentMid, "work()");
    assertThat(midOwner).isNotNull();
    assertThat(midOwner.ownerType()).isEqualTo(concreteBase);

    ConcreteKmpOwner subOwner = hierarchy.findConcreteKmpOwner(overridingSub, "work()");
    assertThat(subOwner).isNotNull();
    assertThat(subOwner.ownerType()).isEqualTo(concreteBase);
    assertThat(subOwner.method().element()).isEqualTo(findMethod(concreteBase, "work"));
  }

  public void testFindConcreteKmpOwner_reannotationsAndNonInstanceMethods() throws IOException {
    addSourceFile("public class OtherAdapter {}", "OtherAdapter.java");
    CompilationUnit unit =
        compileType(
            "ChildOfNewAdapter",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;
            import java.util.List;

            class OpenBase {
              @ObjectiveCKmpMethod(selector = "initWithItems:", adapter = DummyAdapter.class)
              public OpenBase(List<String> items) {}

              @ObjectiveCKmpMethod(selector = "make:", adapter = DummyAdapter.class)
              public static void make(List<String> items) {}

              @ObjectiveCKmpMethod(selector = "work", adapter = DummyAdapter.class)
              public void work() {}
            }

            class SameConfigSub extends OpenBase {
              @ObjectiveCKmpMethod(selector = "initWithItems:", adapter = DummyAdapter.class)
              public SameConfigSub(List<String> items) {
                super(items);
              }

              @ObjectiveCKmpMethod(selector = "make:", adapter = DummyAdapter.class)
              public static void make(List<String> items) {}

              @Override
              @ObjectiveCKmpMethod(selector = "work", adapter = DummyAdapter.class)
              public void work() {}
            }

            class NewSelectorSub extends OpenBase {
              public NewSelectorSub(List<String> items) {
                super(items);
              }

              @Override
              @ObjectiveCKmpMethod(selector = "subWork", adapter = DummyAdapter.class)
              public void work() {}
            }

            class NewAdapterSub extends OpenBase {
              public NewAdapterSub(List<String> items) {
                super(items);
              }

              @Override
              @ObjectiveCKmpMethod(selector = "work", adapter = OtherAdapter.class)
              public void work() {}
            }

            public class ChildOfNewAdapter extends NewAdapterSub {
              public ChildOfNewAdapter(List<String> items) {
                super(items);
              }

              @Override
              public void work() {}
            }
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    TypeElement openBase = findType(unit, "OpenBase");
    TypeElement sameConfigSub = findType(unit, "SameConfigSub");
    TypeElement newSelectorSub = findType(unit, "NewSelectorSub");
    TypeElement newAdapterSub = findType(unit, "NewAdapterSub");
    TypeElement childOfNewAdapter = findType(unit, "ChildOfNewAdapter");

    ConcreteKmpOwner sameConfigOwner = hierarchy.findConcreteKmpOwner(sameConfigSub, "work()");
    assertThat(sameConfigOwner).isNotNull();
    assertThat(sameConfigOwner.ownerType()).isEqualTo(openBase);
    assertThat(hierarchy.getTypeMethods(sameConfigSub).conflictedSignatures()).isEmpty();
    assertThat(hierarchy.findConcreteKmpOwner(sameConfigSub, "<init>(Ljava/util/List;)")).isNull();
    assertThat(hierarchy.findConcreteKmpOwner(sameConfigSub, "make(Ljava/util/List;)")).isNull();
    assertThat(hierarchy.findConcreteKmpOwner(sameConfigSub, "missing()")).isNull();

    for (TypeElement conflicted :
        ImmutableList.of(newSelectorSub, newAdapterSub, childOfNewAdapter)) {
      assertThat(hierarchy.getTypeMethods(conflicted).conflictedSignatures())
          .containsExactly("work()");
      assertThat(hierarchy.findConcreteKmpOwner(conflicted, "work()")).isNull();
    }
  }

  public void testGetTypeMethods_tracksSiblingInterfaceConflicts() {
    CompilationUnit unit =
        compileType(
            "LeafImpl",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;

            interface LeftIface {
              @ObjectiveCKmpMethod(selector = "leftWork", adapter = DummyAdapter.class)
              void work();
            }

            interface RightIface {
              @ObjectiveCKmpMethod(selector = "rightWork", adapter = DummyAdapter.class)
              void work();
            }

            interface CombinedIface extends LeftIface, RightIface {}

            public class LeafImpl implements CombinedIface {
              @Override
              @ObjectiveCKmpMethod(selector = "leftWork", adapter = DummyAdapter.class)
              public void work() {}
            }
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);

    assertThat(hierarchy.getTypeMethods(findType(unit, "CombinedIface")).conflictedSignatures())
        .containsExactly("work()");
    assertThat(hierarchy.getTypeMethods(findType(unit, "LeafImpl")).conflictedSignatures())
        .containsExactly("work()");
  }

  public void testFindConcreteKmpOwner_genericBaseReturnsRawOwnerSignature() {
    CompilationUnit unit =
        compileType(
            "StringSub",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;
            import java.util.List;

            class GenericBase<T> {
              @ObjectiveCKmpMethod(selector = "getItems", adapter = DummyAdapter.class)
              public List<T> getItems() {
                return null;
              }
            }

            public class StringSub extends GenericBase<String> {
              @Override
              public List<String> getItems() {
                return null;
              }
            }
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);
    TypeElement genericBase = findType(unit, "GenericBase");
    TypeElement stringSub = findType(unit, "StringSub");

    ConcreteKmpOwner owner = hierarchy.findConcreteKmpOwner(stringSub, "getItems()");
    assertThat(owner).isNotNull();
    assertThat(owner.ownerType()).isEqualTo(genericBase);
    assertThat(owner.method().element()).isEqualTo(findMethod(genericBase, "getItems"));
    DeclaredType rawReturn = (DeclaredType) owner.method().type().getReturnType();
    assertThat(rawReturn.getTypeArguments()).hasSize(1);
    assertThat(rawReturn.getTypeArguments().get(0).getKind()).isEqualTo(TypeKind.TYPEVAR);
    assertThat(ElementUtil.getAnnotationValue(owner.annotation(), "selector"))
        .isEqualTo("getItems");
  }

  public void testGetTypeMethods_omittedAdapterConflictsWithExplicitAdapter() {
    CompilationUnit unit =
        compileType(
            "OmittedAdapterSub",
            """
            import com.google.j2objc.annotations.ObjectiveCKmpMethod;

            class ExplicitAdapterBase {
              @ObjectiveCKmpMethod(selector = "work", adapter = DummyAdapter.class)
              public void work() {}
            }

            public class OmittedAdapterSub extends ExplicitAdapterBase {
              @Override
              @ObjectiveCKmpMethod(selector = "work")
              public void work() {}
            }
            """);
    KmpMethodHierarchy hierarchy = createHierarchy(unit);

    assertThat(
            hierarchy.getTypeMethods(findType(unit, "OmittedAdapterSub")).conflictedSignatures())
        .containsExactly("work()");
  }
}
