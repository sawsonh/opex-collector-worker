package com.sawsonh.opex.collector.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.List;

/**
 * The architecture rules of {@code core}. Every rule fails the build; there are no exemption lists
 * and no frozen violations.
 */
// @spec ARC-014
@AnalyzeClasses(
    packages = ArchitectureTest.ROOT,
    importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  static final String ROOT = "com.sawsonh.opex.collector";

  private static final String DOMAIN = ROOT + ".domain..";
  private static final String APPLICATION = ROOT + ".application..";
  private static final String INFRASTRUCTURE = ROOT + ".infrastructure..";
  private static final String WIRING = ROOT + ".wiring..";
  private static final String PERSISTENCE = ROOT + ".infrastructure.persistence..";
  private static final String MONGODB_ADAPTER = ROOT + ".infrastructure.persistence.mongodb..";
  private static final String SECRETS = ROOT + ".infrastructure.secrets..";

  private static final List<String> ADAPTERS =
      List.of("inbound", "messaging", "github", "persistence", "secrets");

  private static final List<String> VENDOR_TOKENS =
      List.of("Aws", "Sqs", "Lambda", "EventBridge", "SecretsManager", "Mongo", "Azure");

  // @spec ARC-001
  @ArchTest
  static final ArchRule domainDependsOnlyOnTheJdk =
      classes()
          .that()
          .resideInAPackage(DOMAIN)
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage(DOMAIN, "java..");

  // @spec ARC-002, JOB-PORT-001
  @ArchTest
  static final ArchRule applicationDependsOnlyOnDomainJdkAndSlf4j =
      classes()
          .that()
          .resideInAPackage(APPLICATION)
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage(APPLICATION, DOMAIN, "java..", "org.slf4j..");

  // @spec ARC-001, ARC-002, ARC-003
  @ArchTest
  static final ArchRule layersPointInward =
      layeredArchitecture()
          .consideringOnlyDependenciesInLayers()
          .layer("Domain")
          .definedBy(DOMAIN)
          .layer("Application")
          .definedBy(APPLICATION)
          .layer("Infrastructure")
          .definedBy(INFRASTRUCTURE)
          .layer("Wiring")
          .definedBy(WIRING)
          .whereLayer("Wiring")
          .mayNotBeAccessedByAnyLayer()
          .whereLayer("Infrastructure")
          .mayOnlyBeAccessedByLayers("Wiring")
          .whereLayer("Application")
          .mayOnlyBeAccessedByLayers("Infrastructure", "Wiring")
          .whereLayer("Domain")
          .mayOnlyBeAccessedByLayers("Application", "Infrastructure", "Wiring");

  // @spec ARC-004
  @ArchTest
  static final ArchRule adaptersDoNotDependOnOneAnother =
      classes()
          .that()
          .resideInAPackage(INFRASTRUCTURE)
          .should(dependOnNoOtherAdapterExceptTheAllowedOnes());

  // @spec ARC-005
  @ArchTest
  static final ArchRule mongoAdapterIsReachedOnlyFromPersistenceAndWiring =
      noClasses()
          .that()
          .resideOutsideOfPackages(PERSISTENCE, WIRING)
          .should()
          .dependOnClassesThat()
          .resideInAPackage(MONGODB_ADAPTER);

  // @spec ARC-006
  @ArchTest
  static final ArchRule coreUsesNoCloudSdk =
      noClasses()
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "software.amazon..", "com.amazonaws..", "com.azure..", "com.microsoft.azure..");

  // @spec ARC-007, PER-ERR-002
  @ArchTest
  static final ArchRule mongoTypesStayInPersistence =
      noClasses()
          .that()
          .resideOutsideOfPackages(PERSISTENCE, WIRING)
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("com.mongodb..", "org.bson..");

  // @spec ARC-008
  @ArchTest
  static final ArchRule jacksonStaysInInfrastructureAndWiring =
      noClasses()
          .that()
          .resideOutsideOfPackages(INFRASTRUCTURE, WIRING)
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.fasterxml.jackson..");

  // @spec ARC-009
  @ArchTest
  static final ArchRule interfacesAreNamedForTheirRole =
      classes().that().areInterfaces().should(haveNoVendorTokenInTheirSimpleName());

  // @spec ARC-010
  @ArchTest
  static final ArchRule dtosStayInTheirAdapter =
      classes()
          .that()
          .resideInAnyPackage("..dto..", "..document..")
          .should(beAccessedOnlyFromTheirOwnAdapter());

  // @spec ARC-011
  @ArchTest
  static final ArchRule applicationFieldsAreFinal =
      fields().that().areDeclaredInClassesThat().resideInAPackage(APPLICATION).should().beFinal();

  // @spec ARC-012
  @ArchTest
  static final ArchRule noMutableStaticsOutsideWiring =
      fields()
          .that()
          .areStatic()
          .and()
          .areDeclaredInClassesThat()
          .resideOutsideOfPackage(WIRING)
          .should()
          .beFinal();

  // @spec ARC-013
  @ArchTest
  static final ArchRule secretProviderStaysInWiringAndSecrets =
      noClasses()
          .that()
          .resideOutsideOfPackages(WIRING, SECRETS)
          .should()
          .dependOnClassesThat()
          .haveSimpleName("SecretProvider");

  // @spec ARC-013
  @ArchTest
  static final ArchRule onlyWiringReadsEnvironmentVariables =
      noClasses()
          .that()
          .resideOutsideOfPackage(WIRING)
          .should()
          .callMethod(System.class, "getenv")
          .orShould()
          .callMethod(System.class, "getenv", String.class);

  private static String adapterOf(JavaClass javaClass) {
    String prefix = ROOT + ".infrastructure.";
    String name = javaClass.getPackageName();
    if (!name.startsWith(prefix)) {
      return null;
    }
    String rest = name.substring(prefix.length());
    int dot = rest.indexOf('.');
    return dot < 0 ? rest : rest.substring(0, dot);
  }

  private static ArchCondition<JavaClass> dependOnNoOtherAdapterExceptTheAllowedOnes() {
    return new ArchCondition<>(
        "depend on no other infrastructure adapter, except the allowed ones") {
      @Override
      public void check(JavaClass source, ConditionEvents events) {
        String from = adapterOf(source);
        source.getDirectDependenciesFromSelf().stream()
            .map(dependency -> dependency.getTargetClass())
            .filter(target -> adapterOf(target) != null && ADAPTERS.contains(adapterOf(target)))
            .filter(target -> !adapterOf(target).equals(from))
            .filter(target -> !allowed(from, target))
            .forEach(
                target ->
                    events.add(
                        SimpleConditionEvent.violated(
                            source, source.getName() + " depends on " + target.getName())));
      }
    };
  }

  private static boolean allowed(String fromAdapter, JavaClass target) {
    return "inbound".equals(fromAdapter)
        && ("messaging".equals(adapterOf(target))
            || target.getName().equals(ROOT + ".infrastructure.persistence.DataStoreHealth"));
  }

  private static ArchCondition<JavaClass> haveNoVendorTokenInTheirSimpleName() {
    return new ArchCondition<>("have no vendor technology in their simple name") {
      @Override
      public void check(JavaClass javaClass, ConditionEvents events) {
        VENDOR_TOKENS.stream()
            .filter(token -> javaClass.getSimpleName().contains(token))
            .forEach(
                token ->
                    events.add(
                        SimpleConditionEvent.violated(
                            javaClass, javaClass.getName() + " contains " + token)));
      }
    };
  }

  private static ArchCondition<JavaClass> beAccessedOnlyFromTheirOwnAdapter() {
    return new ArchCondition<>("be accessed only from their own adapter") {
      @Override
      public void check(JavaClass dto, ConditionEvents events) {
        String owner = adapterOf(dto);
        DescribedPredicate<JavaClass> outside =
            DescribedPredicate.describe(
                "outside " + owner, origin -> owner == null || !owner.equals(adapterOf(origin)));
        dto.getDirectDependenciesToSelf().stream()
            .map(dependency -> dependency.getOriginClass())
            .filter(outside)
            .forEach(
                origin ->
                    events.add(
                        SimpleConditionEvent.violated(
                            dto, origin.getName() + " uses " + dto.getName())));
      }
    };
  }
}
