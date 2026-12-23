package viptv

import groovy.json.JsonOutput
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

import javax.inject.Inject

abstract class GenerateLicencesTask extends DefaultTask {
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract ConfigurableFileCollection getMavenArtifacts()

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract ConfigurableFileCollection getExtraInputs()

    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract RegularFileProperty getScript()

    @Input
    abstract Property<String> getPlatform()

    @Input
    abstract Property<String> getPythonExecutable()

    @OutputDirectory
    abstract DirectoryProperty getOutputDir()

    @Inject
    abstract ExecOperations getExecOperations()

    @TaskAction
    void generate() {
        File artifacts = File.createTempFile("licence-artifacts", ".json")
        try {
            artifacts.setText(JsonOutput.toJson(mavenArtifacts.files.collect { it.absolutePath }.sort()), "UTF-8")
            execOperations.exec {
                commandLine(pythonExecutable.get(), script.get().asFile.absolutePath,
                        "--platform", platform.get(),
                        "--artifacts", artifacts.absolutePath,
                        "--out", outputDir.get().asFile.absolutePath)
            }
        } finally {
            artifacts.delete()
        }
    }
}
