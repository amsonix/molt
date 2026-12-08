package io.github.amsonix.molt.internal.bundle;

import io.github.amsonix.molt.internal.transform.StringEncryptionConfig;
import io.github.amsonix.molt.internal.transform.StringEncryptor;

import io.github.amsonix.molt.internal.rename.RenameMapping;

import org.jf.dexlib2.dexbacked.DexBackedDexFile;
import org.jf.dexlib2.AccessFlags;
import org.jf.dexlib2.immutable.ImmutableClassDef;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.rewriter.DexRewriter;
import org.jf.dexlib2.rewriter.Rewriter;
import org.jf.dexlib2.rewriter.RewriterModule;
import org.jf.dexlib2.rewriter.Rewriters;
import org.jf.dexlib2.writer.io.MemoryDataStore;
import org.jf.dexlib2.writer.pool.DexPool;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import io.github.amsonix.molt.internal.util.BuildLog;

/**
 * Rewrites one input dex into one output dex with dexlib2.
 *
 * <p>Renaming a descriptor can change the lexical order of both string_ids and type_ids.
 * DexPool rebuilds the complete reference graph so all indexes remain consistent and sorted.
 */
final class DexBinaryPatchWriter {

    private DexBinaryPatchWriter() {
    }

    static byte[] patch(byte[] input, RenameMapping mapping) throws IOException {
        return patch(input, mapping, Collections.emptySet(), null, null, null, null);
    }

    static byte[] patch(
            byte[] input,
            RenameMapping mapping,
            Set<String> publicClassDescriptors
    ) throws IOException {
        return patch(input, mapping, publicClassDescriptors, null, null, null, null);
    }

    static byte[] patch(
            byte[] input,
            RenameMapping mapping,
            Set<String> publicClassDescriptors,
            StringEncryptionConfig stringConfig
    ) throws IOException {
        return patch(input, mapping, publicClassDescriptors, stringConfig, null, null, null);
    }

    static byte[] patch(
            byte[] input,
            RenameMapping mapping,
            Set<String> publicClassDescriptors,
            StringEncryptionConfig stringConfig,
            DexPerturbationConfig dexPerturb
    ) throws IOException {
        return patch(input, mapping, publicClassDescriptors, stringConfig, dexPerturb, null, null);
    }

    static byte[] patch(
            byte[] input,
            RenameMapping mapping,
            Set<String> publicClassDescriptors,
            StringEncryptionConfig stringConfig,
            DexPerturbationConfig dexPerturb,
            AssetsEncryptConfig assetsEncrypt,
            BuildLog log
    ) throws IOException {
        return patch(
                input,
                mapping,
                publicClassDescriptors,
                stringConfig,
                dexPerturb,
                assetsEncrypt,
                null,
                log
        );
    }

    static byte[] patch(
            byte[] input,
            RenameMapping mapping,
            Set<String> publicClassDescriptors,
            StringEncryptionConfig stringConfig,
            DexPerturbationConfig dexPerturb,
            AssetsEncryptConfig assetsEncrypt,
            DexControlFlowConfig controlFlow,
            BuildLog log
    ) throws IOException {
        if (mapping.entries().isEmpty()
                && publicClassDescriptors.isEmpty()
                && stringConfig == null
                && dexPerturb == null
                && assetsEncrypt == null
                && controlFlow == null) {
            return input;
        }

        DexBackedDexFile dexFile = openDex(input);
        DexTypeRewriter typeRewriter = new DexTypeRewriter(mapping);
        if (!anyTypeNeedsRewrite(dexFile, typeRewriter)
                && !containsClassToPublicize(dexFile, publicClassDescriptors)
                && !containsEncryptableClass(dexFile, stringConfig)
                && !containsAssetsEncryptableClass(dexFile, assetsEncrypt)
                && dexPerturb == null
                && controlFlow == null) {
            return input;
        }

        RewriterModule module = new RewriterModule() {
            @Override
            public Rewriter<String> getTypeRewriter(Rewriters rewriters) {
                return typeRewriter::rewrite;
            }
        };
        DexRewriter dexRewriter = new DexRewriter(module);
        DexPool pool = new DexPool(dexFile.getOpcodes());
        int metadataRewritten = 0;
        int rawCallSites = 0;
        int controlFlowL1 = 0;
        int controlFlowL2 = 0;
        int rawTwoArg = 0;
        java.util.LinkedHashSet<String> metadataResidual = new java.util.LinkedHashSet<>();
        for (ClassDef classDef : dexFile.getClasses()) {
            ClassDef rewritten = dexRewriter.getClassDefRewriter().rewrite(classDef);
            if (publicClassDescriptors.contains(classDef.getType())
                    && !AccessFlags.PUBLIC.isSet(rewritten.getAccessFlags())) {
                rewritten = publicClassDef(rewritten);
            }
            // dexPerturb 对任意类安全（nop 无副作用），不依赖 stringConfig——单独开启也能生效。
            if (dexPerturb != null) {
                rewritten = DexPerturber.INSTANCE.rewriteClass(rewritten, dexPerturb);
            }
            if (stringConfig != null
                    && StringEncryptor.INSTANCE.shouldEncryptClass(classDef.getType(), stringConfig)) {
                rewritten = StringEncryptor.INSTANCE.rewriteClassStrings(rewritten, stringConfig);
            }
            if (assetsEncrypt != null) {
                rewritten = DexAssetEncryptor.INSTANCE.rewriteClass(rewritten, assetsEncrypt);
            }
            // res/raw 加密：把 Resources.openRawResource(I) 改写到同形参的静态 helper。
            // helper 未命中魔数时原样透传，所以即便条目没加密也不会改变行为。
            if (controlFlow != null) {
                DexControlFlow.Outcome controlFlowOutcome =
                        DexControlFlow.INSTANCE.rewriteClass(rewritten, controlFlow);
                rewritten = controlFlowOutcome.getClassDef();
                controlFlowL1 += controlFlowOutcome.getL1Sites();
                controlFlowL2 += controlFlowOutcome.getL2Sites();
            }
            if (assetsEncrypt != null && assetsEncrypt.getRawAssetsHelper() != null) {
                RawResourceOpenRewriter.Outcome rawOutcome = RawResourceOpenRewriter.INSTANCE
                        .rewrite(rewritten, assetsEncrypt.getRawAssetsHelper());
                rewritten = rawOutcome.getClassDef();
                rawCallSites += rawOutcome.getRewritten();
                rawTwoArg += rawOutcome.getTwoArgCallSites();
            }
            // kotlin.Metadata 的 d2 里存的是原始 JVM 描述符，类改名后必须同步，
            // 否则旧类名从注解泄漏（真机产物实测）。d1 靠下标引用 d2，不动 d1。
            KotlinMetadataRewriter.Outcome meta =
                    KotlinMetadataRewriter.INSTANCE.rewrite(rewritten, mapping);
            rewritten = meta.getClassDef();
            metadataRewritten += meta.getRewritten();
            metadataResidual.addAll(meta.getResidual());
            pool.internClass(rewritten);
        }

        MemoryDataStore store = new MemoryDataStore();
        pool.writeTo(store);
        if (log != null) {
            if (rawCallSites > 0) {
                log.info("molt: res/raw 调用点已改写 " + rawCallSites + " 处");
            }
            if (rawTwoArg > 0) {
                log.warn("molt: " + rawTwoArg + " 处 openRawResource(int, TypedValue) 无法同形替换，"
                        + "这些调用仍读原始文件——相应条目请保持明文");
            }
            if (controlFlowL1 > 0 || controlFlowL2 > 0) {
                log.info("molt: 控制流混淆 L1=" + controlFlowL1 + " 处 L2=" + controlFlowL2 + " 处");
            }
            if (metadataRewritten > 0) {
                log.info("molt: kotlin.Metadata 同步改名 " + metadataRewritten + " 处");
            }
            if (!metadataResidual.isEmpty()) {
                log.warn("molt: " + metadataResidual.size()
                        + " 个 kotlin.Metadata 条目仍含已改名类的原始名（无法安全推断，保持原样）: "
                        + metadataResidual.stream().limit(5).reduce((x, y) -> x + ", " + y).orElse(""));
            }
        }
        return store.getData();
    }

    private static boolean containsEncryptableClass(
            DexBackedDexFile dexFile,
            StringEncryptionConfig stringConfig
    ) {
        if (stringConfig == null) {
            return false;
        }
        for (ClassDef classDef : dexFile.getClasses()) {
            if (StringEncryptor.INSTANCE.shouldEncryptClass(classDef.getType(), stringConfig)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAssetsEncryptableClass(
            DexBackedDexFile dexFile,
            AssetsEncryptConfig assetsEncrypt
    ) {
        return assetsEncrypt != null && DexAssetEncryptor.INSTANCE.containsAssetsEncryptableClass(dexFile, assetsEncrypt);
    }

    private static boolean anyTypeNeedsRewrite(
            DexBackedDexFile dexFile,
            DexTypeRewriter typeRewriter
    ) {
        for (int index = 0; index < dexFile.getTypeSection().size(); index++) {
            if (typeRewriter.needsRewrite(dexFile.getTypeSection().get(index))) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsClassToPublicize(
            DexBackedDexFile dexFile,
            Set<String> publicClassDescriptors
    ) {
        if (publicClassDescriptors.isEmpty()) {
            return false;
        }
        for (ClassDef classDef : dexFile.getClasses()) {
            if (publicClassDescriptors.contains(classDef.getType())
                    && !AccessFlags.PUBLIC.isSet(classDef.getAccessFlags())) {
                return true;
            }
        }
        return false;
    }

    private static ClassDef publicClassDef(ClassDef classDef) {
        return new ImmutableClassDef(
                classDef.getType(),
                classDef.getAccessFlags() | AccessFlags.PUBLIC.getValue(),
                classDef.getSuperclass(),
                classDef.getInterfaces(),
                classDef.getSourceFile(),
                classDef.getAnnotations(),
                classDef.getStaticFields(),
                classDef.getInstanceFields(),
                classDef.getDirectMethods(),
                classDef.getVirtualMethods()
        );
    }

    private static DexBackedDexFile openDex(byte[] input) throws IOException {
        return (DexBackedDexFile) DexBackedDexFile.fromInputStream(
                null,
                new ByteArrayInputStream(input)
        );
    }
}
