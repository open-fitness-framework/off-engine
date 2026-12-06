package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Job directory permissions (PROJ-14 AC-9, AC-10, AC-12, EC-4). */
class JobVolumeTest {

  @TempDir Path volume;

  private static String perms(Path path) throws IOException {
    return PosixFilePermissions.toString(Files.getPosixFilePermissions(path));
  }

  private Path job() throws IOException {
    Path job = volume.resolve("job");
    JobVolume.createClosed(job);
    Files.createDirectories(job.resolve("in/sub"));
    Files.writeString(job.resolve("in/a.csv"), "a");
    Files.writeString(job.resolve("in/sub/b.csv"), "b");
    Files.createDirectories(job.resolve("out/r1"));
    Files.writeString(job.resolve("manifest.json"), "{}");
    return job;
  }

  @Test
  void aJobIsClosedUntilItIsOpenedToTheRunner() throws IOException {
    Path job = job();
    assertThat(perms(job)).isEqualTo("rwx------");
    JobVolume.openToRunner(job);
    assertThat(perms(job)).isEqualTo("rwxr-x---");
    assertThat(perms(job.resolve("in"))).isEqualTo("r-xr-xr-x");
    assertThat(perms(job.resolve("in/sub"))).isEqualTo("r-xr-xr-x");
    assertThat(perms(job.resolve("in/a.csv"))).isEqualTo("r--r--r--");
    assertThat(perms(job.resolve("in/sub/b.csv"))).isEqualTo("r--r--r--");
    assertThat(perms(job.resolve("out"))).isEqualTo("rwxr-x---");
    assertThat(perms(job.resolve("out/r1"))).isEqualTo("rwxrwx---");
    assertThat(perms(job.resolve("manifest.json"))).isEqualTo("rw-------");
    assertThatThrownBy(() -> Files.writeString(job.resolve("in/a.csv"), "x"))
        .isInstanceOf(IOException.class);
    assertThatThrownBy(() -> Files.delete(job.resolve("in/sub/b.csv")))
        .isInstanceOf(IOException.class);
  }

  @Test
  void aSingleFileSnapshotIsReadOnlyToo() throws IOException {
    Path job = volume.resolve("single");
    JobVolume.createClosed(job);
    Files.writeString(job.resolve("in"), "content");
    JobVolume.openToRunner(job);
    assertThat(perms(job.resolve("in"))).isEqualTo("r--r--r--");
  }

  @Test
  void deleteRemovesTheReadOnlySnapshotCompletely() throws IOException {
    Path job = job();
    JobVolume.openToRunner(job);
    assertThat(JobVolume.delete(job)).isTrue();
    assertThat(job).doesNotExist();
    assertThat(JobVolume.delete(job)).isTrue();
  }

  @Test
  void sharingGivesTheGroupWhatTheCheckWrote() throws IOException {
    Path out = Files.createDirectories(volume.resolve("out"));
    Path dir = Files.createDirectories(out.resolve("d"));
    Files.writeString(dir.resolve("f.txt"), "x");
    Files.setPosixFilePermissions(
        dir.resolve("f.txt"), PosixFilePermissions.fromString("-w-------"));
    Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
    Files.createSymbolicLink(out.resolve("link"), volume);
    JobVolume.shareWithGroup(out);
    assertThat(perms(dir)).isEqualTo("rwxrwx---");
    assertThat(perms(dir.resolve("f.txt"))).isEqualTo("rw-rw----");
    JobVolume.shareWithGroup(volume.resolve("missing"));
  }

  @Test
  void leftoversAreDeletedButTheSocketDirectoryStays() throws IOException {
    job();
    Files.createDirectories(volume.resolve("run"));
    Files.writeString(volume.resolve("stray.tmp"), "x");
    assertThat(JobVolume.deleteLeftovers(volume)).isEqualTo(2);
    try (var entries = Files.list(volume)) {
      assertThat(entries.map(p -> p.getFileName().toString())).containsExactly("run");
    }
    assertThat(JobVolume.deleteLeftovers(volume.resolve("missing"))).isZero();
  }
}
