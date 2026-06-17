package lermitage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

@Mixin(
        targets = {"p.e.k.lermitage.intellij.extraicons.v.e.c.2026a1a10.d",
                "o.n.g.lermitage.intellij.extratci.s.x.u.2026a1a10.d"})
public class JetBrainsLicenseCheckTransformer {
    @Overwrite
    public static Boolean a(String var0, boolean var1, String var2) {
        return true;
    }
}
