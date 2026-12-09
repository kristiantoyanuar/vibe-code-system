package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.notFound;

import java.io.IOException;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The Git copy of what is built, read only, for the admin app. */
@RestController
@RequestMapping("/api/git")
class GitController {

    private final GitCopy git;

    GitController(GitCopy git) {
        this.git = git;
    }

    @GetMapping("/commits")
    List<GitCopy.Commit> commits() throws IOException {
        return git.history();
    }

    @GetMapping("/commits/{id}")
    List<GitCopy.Content> commit(@PathVariable String id) throws IOException {
        List<GitCopy.Content> changes = git.changes(id);
        if (changes == null) {
            throw notFound("no such commit");
        }
        return changes;
    }
}
