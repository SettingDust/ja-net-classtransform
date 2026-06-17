package settingdust.janet.classtransform.compile;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class JavaSourceUnit {
    private static final Pattern PACKAGE_PATTERN = Pattern.compile("(?m)^\\s*package\\s+([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*)\\s*;");
    private static final Pattern TYPE_PATTERN = Pattern.compile(
        "(?m)^\\s*(?:@[\\w.$]+(?:\\([^)]*\\))?\\s*)*(?:(?:public|protected|private|abstract|final|static|strictfp)\\s+)*(?:class|interface|enum|@interface)\\s+([A-Za-z_$][\\w$]*)"
    );

    private final String fileName;
    private final String source;
    private final String packageName;
    private final String mainTypeName;

    public JavaSourceUnit(final String fileName, final String source) {
        if (fileName == null || fileName.trim().isEmpty()) {
            throw new IllegalArgumentException("fileName must not be blank");
        }
        if (source == null) {
            throw new IllegalArgumentException("source must not be null");
        }
        this.fileName = fileName;
        this.source = source;
        this.packageName = findPackageName(source);
        this.mainTypeName = findMainTypeName(fileName, source);
    }

    public String getFileName() {
        return fileName;
    }

    public String getSource() {
        return source;
    }

    public String getPackageName() {
        return packageName;
    }

    public String getMainTypeName() {
        return mainTypeName;
    }

    public String getQualifiedName() {
        if (packageName.isEmpty()) {
            return mainTypeName;
        }
        return packageName + "." + mainTypeName;
    }

    private static String findPackageName(final String source) {
        final Matcher matcher = PACKAGE_PATTERN.matcher(source);
        if (!matcher.find()) {
            return "";
        }
        return matcher.group(1);
    }

    private static String findMainTypeName(final String fileName, final String source) {
        final Matcher matcher = TYPE_PATTERN.matcher(source);
        if (matcher.find()) {
            return matcher.group(1);
        }

        String normalized = fileName.replace('\\', '/');
        final int slash = normalized.lastIndexOf('/');
        if (slash >= 0) {
            normalized = normalized.substring(slash + 1);
        }
        if (normalized.endsWith(".java")) {
            return normalized.substring(0, normalized.length() - ".java".length());
        }
        throw new IllegalArgumentException("Could not determine main type name for " + fileName);
    }
}
