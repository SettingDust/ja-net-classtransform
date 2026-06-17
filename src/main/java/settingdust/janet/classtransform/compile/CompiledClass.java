package settingdust.janet.classtransform.compile;

public final class CompiledClass {
    private final String className;
    private final byte[] bytes;

    public CompiledClass(final String className, final byte[] bytes) {
        if (className == null || className.trim().isEmpty()) {
            throw new IllegalArgumentException("className must not be blank");
        }
        if (bytes == null) {
            throw new IllegalArgumentException("bytes must not be null");
        }
        this.className = className;
        this.bytes = bytes.clone();
    }

    public String getClassName() {
        return className;
    }

    public byte[] getBytes() {
        return bytes.clone();
    }
}
