import json
from pathlib import Path
import shutil
import tempfile
import unittest

from scripts.ci.maven_inventory import capture


_ROOT = """
<groupId>fixture.maven</groupId><artifactId>reactor</artifactId>
<version>1.0</version><packaging>pom</packaging>
<modules><module>services</module><module>app</module></modules>
<profiles><profile><id>default-extra</id>
  <activation><activeByDefault>true</activeByDefault></activation>
  <modules><module>extra</module></modules>
</profile></profiles>
"""
_PARENT = """
<parent>
  <groupId>fixture.maven</groupId><artifactId>reactor</artifactId><version>1.0</version>
</parent>
"""
_SERVICES = _PARENT + """
<artifactId>services</artifactId><packaging>pom</packaging>
<modules><module>library</module></modules>
"""
_LIBRARY = """
<parent>
  <groupId>fixture.maven</groupId><artifactId>services</artifactId><version>1.0</version>
</parent>
<artifactId>common</artifactId>
"""
_APP = _PARENT + """
<groupId>fixture.app</groupId><artifactId>common</artifactId>
<dependencies><dependency>
  <groupId>fixture.maven</groupId><artifactId>common</artifactId><version>1.0</version>
</dependency></dependencies>
"""


@unittest.skipUnless(shutil.which("mvn"), "Maven is required for reactor integration tests")
class MavenInventoryTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="episteme fixture ")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.repo = self.root / "checkout"
        self.output = self.root / "capture"
        self.output.mkdir()

    def pom(self, module: str, body: str) -> None:
        directory = self.repo / module
        directory.mkdir(parents=True, exist_ok=True)
        (directory / "pom.xml").write_text(
            f"<project><modelVersion>4.0.0</modelVersion>{body}</project>", encoding="utf-8")

    def test_captures_the_reactor_by_path_and_includes_empty_projects(self):
        self.pom(".", _ROOT)
        self.pom("services", _SERVICES)
        self.pom("services/library", _LIBRARY)
        self.pom("app", _APP)
        self.pom("extra", _PARENT + "<artifactId>extra</artifactId>")
        self.pom("not-a-module", _PARENT + "<artifactId>unselected</artifactId>")
        stale = self.repo / "not-a-module" / "dependency-tree.json"
        stale.write_text("stale", encoding="utf-8")

        captured = capture(self.repo, self.output)
        self.assertEqual([".", "app", "extra", "services", "services/library"],
                         [item["module_path"] for item in captured])
        self.assertEqual([f"module-{index:03d}.json" for index in range(5)],
                         [item["tree"] for item in captured])
        trees = {item["module_path"]: json.loads((self.output / item["tree"]).read_text(encoding="utf-8"))
                 for item in captured}
        self.assertEqual("reactor", trees["."]["artifactId"])
        self.assertEqual("fixture.app", trees["app"]["groupId"])
        self.assertEqual("fixture.maven", trees["services/library"]["groupId"])
        self.assertEqual("common", trees["app"]["artifactId"])
        self.assertEqual("common", trees["services/library"]["artifactId"])
        self.assertEqual("fixture.maven", trees["app"]["children"][0]["groupId"])
        self.assertEqual([], trees["extra"].get("children", []))
        self.assertEqual("stale", stale.read_text(encoding="utf-8"))

    def test_refuses_external_reactor_module(self):
        self.pom(".", """
            <groupId>fixture.maven</groupId><artifactId>reactor</artifactId><version>1.0</version>
            <packaging>pom</packaging><modules><module>../outside</module></modules>
            """)
        self.pom("../outside", """
            <groupId>fixture.maven</groupId><artifactId>outside</artifactId><version>1.0</version>
            <packaging>pom</packaging>
            """)

        with self.assertRaisesRegex(RuntimeError, "outside the repository"):
            capture(self.repo, self.output)
        self.assertEqual([], list(self.output.iterdir()))

    def test_maven_failure_does_not_publish_a_partial_inventory(self):
        self.pom(".", _ROOT)
        self.pom("services", _SERVICES)

        with self.assertRaisesRegex(RuntimeError, "Maven reactor capture failed"):
            capture(self.repo, self.output)
        self.assertEqual([], list(self.output.iterdir()))


if __name__ == "__main__":
    unittest.main()
