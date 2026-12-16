import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.api.file.DirectoryProperty

abstract class PreparePumpkinAssetsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDirectory: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val prepareScript: RegularFileProperty

    @get:Input
    abstract val python: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:org.gradle.api.tasks.Internal
    abstract val repositoryDirectory: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun prepare() {
        execOperations.exec {
            workingDir = repositoryDirectory.get().asFile
            commandLine(
                python.get(),
                prepareScript.get().asFile,
                sourceDirectory.singleFile,
                outputDirectory.get().asFile,
            )
        }.assertNormalExitValue()
    }
}
