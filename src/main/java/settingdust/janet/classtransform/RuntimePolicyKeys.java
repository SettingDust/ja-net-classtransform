package settingdust.janet.classtransform;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

final class RuntimePolicyKeys {
    private RuntimePolicyKeys() {
    }

    static String normalizeTargetClassName(final String targetClassName) {
        return requireText(targetClassName, "targetClassName").replace('/', '.');
    }

    static String loaderIdentity(final ClassLoader loader) {
        return InstrumentationSourceRuntime.identityKey(loader);
    }

    static CompileCacheKey compileCacheKey(
        final String sourceFingerprint,
        final ClassLoader targetLoader,
        final CompilerVisibilityDomain compilerVisibilityDomain,
        final String metadataFingerprint
    ) {
        return new CompileCacheKey(
            sourceFingerprint,
            loaderIdentity(targetLoader),
            compilerVisibilityDomain,
            metadataFingerprint
        );
    }

    static RegistrationKey registrationKey(
        final String sourceFingerprint,
        final String targetClassName,
        final ClassLoader targetLoader,
        final String transformerBinaryNamespace
    ) {
        return new RegistrationKey(
            sourceFingerprint,
            normalizeTargetClassName(targetClassName),
            loaderIdentity(targetLoader),
            transformerBinaryNamespace
        );
    }

    static TransformDispatchKey transformDispatchKey(final String targetClassName, final ClassLoader targetLoader) {
        return new TransformDispatchKey(normalizeTargetClassName(targetClassName), loaderIdentity(targetLoader));
    }

    static String requireText(final String value, final String name) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    static final class CompilerVisibilityDomain {
        private final List<String> loaderIdentities;

        private CompilerVisibilityDomain(final List<String> loaderIdentities) {
            this.loaderIdentities = Collections.unmodifiableList(new ArrayList<>(loaderIdentities));
        }

        static CompilerVisibilityDomain of(final List<ClassLoader> classLoaders) {
            final List<String> identities = new ArrayList<>();
            for (final ClassLoader classLoader : classLoaders) {
                identities.add(loaderIdentity(classLoader));
            }
            return new CompilerVisibilityDomain(identities);
        }

        List<String> getLoaderIdentities() {
            return loaderIdentities;
        }

        @Override
        public boolean equals(final Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof CompilerVisibilityDomain)) {
                return false;
            }
            final CompilerVisibilityDomain that = (CompilerVisibilityDomain) other;
            return loaderIdentities.equals(that.loaderIdentities);
        }

        @Override
        public int hashCode() {
            return loaderIdentities.hashCode();
        }

        @Override
        public String toString() {
            return "CompilerVisibilityDomain" + loaderIdentities;
        }
    }

    static final class CompileCacheKey {
        private final String sourceFingerprint;
        private final String targetLoaderIdentity;
        private final CompilerVisibilityDomain compilerVisibilityDomain;
        private final String metadataFingerprint;

        private CompileCacheKey(
            final String sourceFingerprint,
            final String targetLoaderIdentity,
            final CompilerVisibilityDomain compilerVisibilityDomain,
            final String metadataFingerprint
        ) {
            this.sourceFingerprint = requireText(sourceFingerprint, "sourceFingerprint");
            this.targetLoaderIdentity = requireText(targetLoaderIdentity, "targetLoaderIdentity");
            this.compilerVisibilityDomain = Objects.requireNonNull(compilerVisibilityDomain, "compilerVisibilityDomain");
            this.metadataFingerprint = requireText(metadataFingerprint, "metadataFingerprint");
        }

        String getSourceFingerprint() { return sourceFingerprint; }
        String getTargetLoaderIdentity() { return targetLoaderIdentity; }
        CompilerVisibilityDomain getCompilerVisibilityDomain() { return compilerVisibilityDomain; }
        String getMetadataFingerprint() { return metadataFingerprint; }

        @Override
        public boolean equals(final Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof CompileCacheKey)) {
                return false;
            }
            final CompileCacheKey that = (CompileCacheKey) other;
            return sourceFingerprint.equals(that.sourceFingerprint)
                && targetLoaderIdentity.equals(that.targetLoaderIdentity)
                && compilerVisibilityDomain.equals(that.compilerVisibilityDomain)
                && metadataFingerprint.equals(that.metadataFingerprint);
        }

        @Override
        public int hashCode() {
            return Objects.hash(sourceFingerprint, targetLoaderIdentity, compilerVisibilityDomain, metadataFingerprint);
        }

        @Override
        public String toString() {
            return "CompileCacheKey{" +
                "sourceFingerprint='" + sourceFingerprint + '\'' +
                ", targetLoaderIdentity='" + targetLoaderIdentity + '\'' +
                ", compilerVisibilityDomain=" + compilerVisibilityDomain +
                ", metadataFingerprint='" + metadataFingerprint + '\'' +
                '}';
        }
    }

    static final class RegistrationKey {
        private final String sourceFingerprint;
        private final String targetClassName;
        private final String targetLoaderIdentity;
        private final String transformerBinaryNamespace;

        private RegistrationKey(
            final String sourceFingerprint,
            final String targetClassName,
            final String targetLoaderIdentity,
            final String transformerBinaryNamespace
        ) {
            this.sourceFingerprint = requireText(sourceFingerprint, "sourceFingerprint");
            this.targetClassName = requireText(targetClassName, "targetClassName");
            this.targetLoaderIdentity = requireText(targetLoaderIdentity, "targetLoaderIdentity");
            this.transformerBinaryNamespace = requireText(transformerBinaryNamespace, "transformerBinaryNamespace");
        }

        String getSourceFingerprint() { return sourceFingerprint; }
        String getTargetClassName() { return targetClassName; }
        String getTargetLoaderIdentity() { return targetLoaderIdentity; }
        String getTransformerBinaryNamespace() { return transformerBinaryNamespace; }

        @Override
        public boolean equals(final Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof RegistrationKey)) {
                return false;
            }
            final RegistrationKey that = (RegistrationKey) other;
            return sourceFingerprint.equals(that.sourceFingerprint)
                && targetClassName.equals(that.targetClassName)
                && targetLoaderIdentity.equals(that.targetLoaderIdentity)
                && transformerBinaryNamespace.equals(that.transformerBinaryNamespace);
        }

        @Override
        public int hashCode() {
            return Objects.hash(sourceFingerprint, targetClassName, targetLoaderIdentity, transformerBinaryNamespace);
        }

        @Override
        public String toString() {
            return "RegistrationKey{" +
                "sourceFingerprint='" + sourceFingerprint + '\'' +
                ", targetClassName='" + targetClassName + '\'' +
                ", targetLoaderIdentity='" + targetLoaderIdentity + '\'' +
                ", transformerBinaryNamespace='" + transformerBinaryNamespace + '\'' +
                '}';
        }
    }

    static final class TransformDispatchKey {
        private final String normalizedTargetClassName;
        private final String targetLoaderIdentity;

        private TransformDispatchKey(final String normalizedTargetClassName, final String targetLoaderIdentity) {
            this.normalizedTargetClassName = requireText(normalizedTargetClassName, "normalizedTargetClassName");
            this.targetLoaderIdentity = requireText(targetLoaderIdentity, "targetLoaderIdentity");
        }

        String getNormalizedTargetClassName() { return normalizedTargetClassName; }
        String getTargetLoaderIdentity() { return targetLoaderIdentity; }

        @Override
        public boolean equals(final Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof TransformDispatchKey)) {
                return false;
            }
            final TransformDispatchKey that = (TransformDispatchKey) other;
            return normalizedTargetClassName.equals(that.normalizedTargetClassName)
                && targetLoaderIdentity.equals(that.targetLoaderIdentity);
        }

        @Override
        public int hashCode() {
            return Objects.hash(normalizedTargetClassName, targetLoaderIdentity);
        }

        @Override
        public String toString() {
            return "TransformDispatchKey{" +
                "normalizedTargetClassName='" + normalizedTargetClassName + '\'' +
                ", targetLoaderIdentity='" + targetLoaderIdentity + '\'' +
                '}';
        }
    }
}
