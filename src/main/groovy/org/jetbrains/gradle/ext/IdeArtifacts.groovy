package org.jetbrains.gradle.ext

import groovy.transform.CompileStatic
import org.gradle.api.Action
import org.gradle.api.DefaultTask
import org.gradle.api.NamedDomainObjectFactory
import org.gradle.api.Project
import org.gradle.api.artifacts.ArtifactCollection
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

import javax.inject.Inject
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

abstract class TypedArtifact implements MapConvertible {
  Project project
  ArtifactType type

  TypedArtifact(Project project, ArtifactType type) {
    this.type = type
    this.project = project
  }

  @CompileStatic
  @Override
  Map<String, ?> toMap() {
    return ["type":type]
  }

  abstract void buildTo(File destination)
}

abstract class RecursiveArtifact extends TypedArtifact {
  String name
  public final List<TypedArtifact> children = new ArrayList<>()

  @Inject
  RecursiveArtifact(Project project, String name, ArtifactType type) {
    super(project, type)
    this.name = name
  }

  DirectoryArtifact directory(String name, Action<RecursiveArtifact> action = {}) {
    RecursiveArtifact newDir = project.objects.newInstance(DirectoryArtifact, project, name)
    action.execute(newDir)
    children.add(newDir)
    return newDir
  }

  ArchiveArtifact archive(String name, Action<RecursiveArtifact> action = {}) {
    RecursiveArtifact newArchive = project.objects.newInstance(ArchiveArtifact, project, name)
    action.execute(newArchive)
    children.add(newArchive)
    return newArchive
  }

  LibraryFiles libraryFiles(Configuration configuration) {
    def child = new LibraryFiles(project, configuration)
    children.add(child)
    return child
  }

  ModuleOutput moduleOutput(String moduleName) {
    def child = new ModuleOutput(project, moduleName)
    children.add(child)
    return child
  }

  ModuleTestOutput moduleTestOutput(String moduleName) {
    def child = new ModuleTestOutput(project, moduleName)
    children.add(child)
    return child
  }

  ModuleSrc moduleSrc(String moduleName) {
    def child = new ModuleSrc(project, moduleName)
    children.add(child)
    return child
  }

  ArtifactRef artifact(String artifactName) {
    def child = new ArtifactRef(project, artifactName)
    children.add(child)
    return child
  }

  FileCopy file(Object... files) {
    def child = new FileCopy(project, project.files(files))
    children.add(child)
    return child
  }

  DirCopy directoryContent(Object... dirs) {
    def child = new DirCopy(project, project.files(dirs))
    children.add(child)
    return child
  }

  ExtractedArchive extractedDirectory(Object... archivePaths) {
    def child = new ExtractedArchive(project, project.files(archivePaths))
    children.add(child)
    return child
  }

  @CompileStatic
  @Override
  Map<String, ?> toMap() {
    return super.toMap() << (["name": name, "children": children*.toMap()] as Map<String, ?>)
  }
}

class TopLevelArtifact extends RecursiveArtifact {
  @Inject
  TopLevelArtifact(Project project, String name) {
    super(project, name, ArtifactType.ARTIFACT)
  }

  @Override
  void buildTo(File destination) {
    children.forEach { TypedArtifact it ->
      it.buildTo(destination)
    }
  }

  @CompileStatic
  @Override
  Map<String, ?> toMap() {
    return super.toMap()
  }
}

class TopLevelArtifactFactory implements NamedDomainObjectFactory<TopLevelArtifact> {
  Project myProject

  TopLevelArtifactFactory(Project project) {
    myProject = project
  }

  @Override
  TopLevelArtifact create(String name) {
    return myProject.objects.newInstance(TopLevelArtifact, myProject, name)
  }
}

class DirectoryArtifact extends RecursiveArtifact {
  @Inject
  DirectoryArtifact(Project project, String name) {
    super(project, name, ArtifactType.DIR)
  }

  @Override
  void buildTo(File destination) {
    def newDir = new File(destination, name)
    newDir.mkdirs()
    children.forEach {
      it.buildTo(newDir)
    }
  }
}

class ArchiveArtifact extends RecursiveArtifact {
  @Inject
  ArchiveArtifact(Project project, String name) {
    super(project, name, ArtifactType.ARCHIVE)
  }

  @Override
  void buildTo(File destination) {
    def randomName = "archive_" + (new Random().nextInt())
    def temp = project.layout.buildDirectory.dir("tmp").get().dir(randomName).asFile
    temp.mkdirs()

    children.forEach { TypedArtifact it ->
      it.buildTo(temp)
    }

    createArchive(name, temp, destination)
  }

  static def createArchive(String archiveName, File inputDir, File destinationDir) {

    ZipOutputStream output = new ZipOutputStream(new FileOutputStream(new File(destinationDir, archiveName)))

    output.withCloseable { closeableOutput ->
      inputDir.eachFileRecurse { file ->
        if (!file.isFile()) {
          return
        }

        String relativePath = inputDir.relativePath(file);
        closeableOutput.putNextEntry(new ZipEntry(relativePath));

        Files.copy(file.toPath(), closeableOutput)
        closeableOutput.closeEntry(); // End of current document in ZIP
      }

    }
  }
}


class LibraryFiles extends TypedArtifact {
  Configuration configuration

  LibraryFiles(Project project, Configuration configuration) {
    super(project, ArtifactType.LIBRARY_FILES)
    this.configuration = configuration
  }

  @CompileStatic
  @Override
  Map<String, ?> toMap() {
    ArtifactCollection artifacts = configuration.getIncoming().artifactView({
      it.lenient(true)
      //it.componentFilter(Specs.SATISFIES_ALL)
    }).getArtifacts()

    def libraries = artifacts.artifacts
            .collect { it.id.componentIdentifier }
            .findAll { it instanceof ModuleComponentIdentifier }
            .collect { ModuleComponentIdentifier moduleComponentId = it as ModuleComponentIdentifier
              return ["group":moduleComponentId.group, "artifact": moduleComponentId.module, "version": moduleComponentId.version]
            }
    return super.toMap() << (["libraries": libraries] as Map<String, ?>)
  }

  @Override
  void buildTo(File destination) {
    ArtifactCollection artifacts = configuration.getIncoming().artifactView({
      it.lenient(true)
      //it.componentFilter(Specs.SATISFIES_ALL)
    }).getArtifacts()

    def libraries = artifacts.artifacts
            .findAll { it.id.componentIdentifier instanceof ModuleComponentIdentifier }
            .collect { it.file }

    project.copy {
      from libraries
      into destination
    }
  }
}

abstract class ModuleBasedArtifact extends TypedArtifact {
  String moduleName
  ModuleBasedArtifact(Project project, String name, ArtifactType type) {
    super(project, type)
    moduleName = name
  }

  @CompileStatic
  @Override
  Map<String, ?> toMap() {
    return super.toMap() << (["moduleName": moduleName] as Map<String, ?>)
  }

  protected Project findProject() {
    def find = project.rootProject.allprojects.find { it.idea.module.name == moduleName }
    if (find == null) {
      project.logger.warn("Failed to find gradle project for with idea module name ${moduleName}")
    }
    return find
  }
}

class ModuleOutput extends ModuleBasedArtifact {
  ModuleOutput(Project project, String name) {
    super(project, name, ArtifactType.MODULE_OUTPUT)
  }

  @Override
  void buildTo(File destination) {
    def project = findProject()
    if (project == null) {
      return
    }
    def mainOutput = project.sourceSets["main"].output
    project.copy {
      from mainOutput.classesDirs + mainOutput.resourcesDir + mainOutput.dirs
      into destination
    }
  }
}

class ModuleTestOutput extends ModuleBasedArtifact {
  ModuleTestOutput(Project project, String name) {
    super(project, name, ArtifactType.MODULE_TEST_OUTPUT)
  }

  @Override
  void buildTo(File destination) {
    def project = findProject()
    if (project == null) {
      return
    }
    def testOutput = project.sourceSets["test"].output
    project.copy {
      from testOutput.classesDirs + testOutput.resourcesDir + testOutput.dirs
      into destination
    }
  }
}

class ModuleSrc extends ModuleBasedArtifact {
  ModuleSrc(Project project, String name) {
    super(project, name, ArtifactType.MODULE_SRC)
  }

  @Override
  void buildTo(File destination) {
    def project = findProject()
    if (project == null) {
      return
    }
    project.copy {
      from { project.sourceSets.collect { it.allSource } }
      into destination
    }
  }
}

class ArtifactRef extends TypedArtifact {
  String artifactName
  ArtifactRef(Project project, String name) {
    super(project, ArtifactType.ARTIFACT_REF)
    artifactName = name
  }

  @CompileStatic
  @Override
  Map<String, ?> toMap() {
    return super.toMap() << (["artifactName": artifactName] as Map<String, ?>)
  }

  @Override
  void buildTo(File destination) {
    def referredArtifact = project.idea.project.settings.ideArtifacts[artifactName]
    if (referredArtifact != null) {
      referredArtifact.buildTo(destination)
    }
  }
}

abstract class FileBasedArtifact extends TypedArtifact {
  ConfigurableFileCollection sources
  FileBasedArtifact(Project project, ConfigurableFileCollection sourceFiles, ArtifactType type) {
    super(project, type)
    sources = sourceFiles
  }

  protected abstract Set<File> filter(Set<File> sources)

  @CompileStatic
  @Override
  Map<String, ?> toMap() {
    def filteredFiles = filter(sources.files)
    return super.toMap() << (["sourceFiles": filteredFiles.collect { it.absolutePath.replace('\\' as char, '/' as char) }] as Map<String, ?>)
  }
}

class FileCopy extends FileBasedArtifact {
  FileCopy(Project project, ConfigurableFileCollection sourceFiles) {
    super(project, sourceFiles, ArtifactType.FILE)
  }

  String outputFileName

  void setOutputFileName(String name) {
    if (name != null && (!name.trim() || name in ['.', '..'] ||
        name.contains('/') || name.contains('\\') || name.contains(':') || name.contains('\u0000'))) {
      throw new IllegalArgumentException("outputFileName must be a single non-blank file name")
    }
    outputFileName = name
  }

  @Override
  Map<String, ?> toMap() {
    def model = super.toMap()
    if (outputFileName != null) {
      model.outputFileName = outputFileName
    }
    return model
  }

  @Override
  Set<File> filter(Set<File> sources) {
    def files = sources.findAll { it.isFile() }
    if (outputFileName != null && files.size() > 1) {
      throw new IllegalArgumentException("outputFileName cannot be used with multiple files")
    }
    return files
  }

  @Override
  void buildTo(File destination) {
    if (!destination.isDirectory()) {
      return
    }

    def filtered = filter(sources.files)
    def targetName = outputFileName
    if (targetName != null && Files.isSymbolicLink(new File(destination, targetName).toPath())) {
      throw new IllegalArgumentException("outputFileName must not target a symbolic link")
    }
    project.copy {
      from filtered
      into destination
      if (targetName != null) {
        rename { String ignored -> targetName }
      }
    }
  }
}

class DirCopy extends FileBasedArtifact {
  DirCopy(Project project, ConfigurableFileCollection sourceDirs) {
    super(project, sourceDirs, ArtifactType.DIR_CONTENT)
  }

  @Override
  Set<File> filter(Set<File> sources) {
    return sources.findAll { it.isDirectory() }
  }

  @Override
  void buildTo(File destination) {
    if (!destination.isDirectory()) {
      return
    }

    def filtered = filter(sources.files)
    project.copy {
      from filtered
      into destination
    }
  }
}

class ExtractedArchive extends FileBasedArtifact {
  ExtractedArchive(Project project, ConfigurableFileCollection sourceArchives) {
    super(project, sourceArchives, ArtifactType.EXTRACTED_DIR)
  }

  @Override
  Set<File> filter(Set<File> sources) {
    return sources.findAll { it.isFile() }
  }

  @Override
  void buildTo(File destination) {
    if (!destination.isDirectory()) {
      return
    }

    def filtered = filter(sources.files)
    project.copy {
      from filtered.collect { project.zipTree(it) }
      into destination
    }
  }
}

enum ArtifactType {
  ARTIFACT,
  DIR, ARCHIVE,
  LIBRARY_FILES, MODULE_OUTPUT, MODULE_TEST_OUTPUT, MODULE_SRC, FILE, DIR_CONTENT, EXTRACTED_DIR,
  ARTIFACT_REF
}

class BuildIdeArtifact extends DefaultTask {
  public static final String DEFAULT_DESTINATION = "idea-artifacts"

  @Internal
  RecursiveArtifact artifact
  File outputDirectory = null

  BuildIdeArtifact() {
    // The artifact cannot be used as input, so the task cannot declare its inputs
    // and should always be out-of-date.
    outputs.upToDateWhen { false }
  }

  @TaskAction
  void createArtifact() {
    if (artifact == null) {
      project.logger.warn("artifact not specified for task ${this.name}")
      return
    }

    artifact.buildTo(getOutputDirectory())
  }

  @OutputDirectory
  File getOutputDirectory() {
    if (outputDirectory == null) {
      outputDirectory = project.layout.buildDirectory
                               .dir(DEFAULT_DESTINATION).get()
                               .dir(artifact.name)
                               .asFile
    }
    outputDirectory.mkdirs()
    return outputDirectory
  }

}