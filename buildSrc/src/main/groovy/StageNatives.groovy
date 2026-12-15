import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.*

abstract class StageNatives extends DefaultTask {
    @Internal abstract DirectoryProperty getNativesDir()
    @InputFiles @PathSensitive(PathSensitivity.RELATIVE) abstract ConfigurableFileCollection getNativeFiles()
    @Internal abstract DirectoryProperty getHelperDir()
    @InputFiles @PathSensitive(PathSensitivity.RELATIVE) abstract ConfigurableFileCollection getHelperSources()
    @InputFile abstract RegularFileProperty getNoticesFile()
    @Input abstract ListProperty<String> getPlatforms()
    @Input abstract Property<Boolean> getStrict()
    @OutputDirectory abstract DirectoryProperty getOutputDir()

    static String sha256(File f) {
        def md = java.security.MessageDigest.getInstance('SHA-256')
        f.withInputStream { ins ->
            byte[] buf = new byte[65536]
            int n
            while ((n = ins.read(buf)) > 0) md.update(buf, 0, n)
        }
        return md.digest().encodeHex().toString()
    }

    /** Same as source_digest in scripts/build-helpers.sh. */
    static String sourceDigest(File helperDir) {
        def files = []
        files << new File(helperDir, 'Cargo.toml') << new File(helperDir, 'Cargo.lock') << new File(helperDir, '.cargo/config.toml')
        new File(helperDir, 'src').eachFileRecurse(groovy.io.FileType.FILES) { files << it }
        def lines = files.collect { f ->
            def rel = helperDir.toPath().relativize(f.toPath()).toString().replace(File.separatorChar, (char) '/')
            [rel, sha256(f) + '  ' + rel + '\n']
        }.sort { a, b -> a[0] <=> b[0] }.collect { it[1] }.join('')
        def md = java.security.MessageDigest.getInstance('SHA-256')
        return md.digest(lines.getBytes('UTF-8')).encodeHex().toString()
    }

    @TaskAction
    void stage() {
        def out = outputDir.get().asFile
        out.deleteDir()
        def natives = new File(out, 'natives')
        natives.mkdirs()
        def current = sourceDigest(helperDir.get().asFile)
        def manifest = [source_digest: current, platforms: [:]]
        def problems = []
        platforms.get().each { plat ->
            def dir = new File(nativesDir.get().asFile, plat)
            def info = new File(dir, 'BUILDINFO.json')
            if (!info.isFile()) { problems << "${plat}: not built (no natives/${plat}/BUILDINFO.json)"; return }
            def bi = new groovy.json.JsonSlurper().parse(info)
            def bin = new File(dir, bi.file as String)
            if (bi.platform != plat || !(bi.file in ['p2pjoin-helper', 'p2pjoin-helper.exe'])) {
                problems << "${plat}: BUILDINFO.json does not describe this platform"; return
            }
            if (!bin.isFile()) { problems << "${plat}: ${bi.file} is missing"; return }
            // Copy first, then check the copy: what is verified is exactly what gets packaged, even if
            // natives/ changes while this runs.
            def dest = new File(natives, plat)
            dest.mkdirs()
            def staged = new File(dest, bin.name)
            java.nio.file.Files.copy(bin.toPath(), staged.toPath())
            def actual = sha256(staged)
            if (actual != bi.sha256 || staged.length() != (bi.size as long)) {
                staged.delete(); dest.delete()
                problems << "${plat}: ${bi.file} does not match BUILDINFO.json (altered or partial)"; return
            }
            if (bi.source_digest != current) {
                staged.delete(); dest.delete()
                problems << "${plat}: built from other helper source (${bi.commit}); rebuild it"; return
            }
            if (bi.dirty) {
                problems << "${plat}: built from uncommitted helper changes; commit and rebuild"
                if (strict.get()) { staged.delete(); dest.delete(); return }
            }
            manifest.platforms[plat] = [file: bi.file, sha256: actual, size: staged.length(), target: bi.target, commit: bi.commit]
        }
        java.nio.file.Files.copy(noticesFile.get().asFile.toPath(), new File(natives, 'THIRD-PARTY-NOTICES.html').toPath())
        new File(natives, 'manifest.json').text = groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(manifest))
        if (problems) {
            def msg = "Native helpers:\n  " + problems.join('\n  ')
            if (strict.get()) throw new GradleException(msg + "\nRun scripts/build-helpers.sh (macOS ones on a Mac).")
            logger.warn(msg + "\n(those platforms are left out of this build)")
        }
    }
}
