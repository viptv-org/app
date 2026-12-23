package viptv

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

import javax.inject.Inject

abstract class CheckLicencesTask extends DefaultTask {
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract DirectoryProperty getReportsDir()

    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract RegularFileProperty getScript()

    @OutputFile
    abstract RegularFileProperty getMarker()

    @Inject
    abstract ExecOperations getExecOperations()

    @TaskAction
    void check() {
        File markerFile = marker.get().asFile
        markerFile.parentFile.mkdirs()
        execOperations.exec {
            commandLine("python3", script.get().asFile.absolutePath,
                    "--check-reports", reportsDir.get().asFile.absolutePath,
                    "--marker", markerFile.absolutePath)
        }
    }
}
