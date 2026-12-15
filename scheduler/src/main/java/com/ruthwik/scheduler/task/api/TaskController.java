package com.ruthwik.scheduler.task.api;

import com.ruthwik.scheduler.task.service.TaskService;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("api")
@RequestMapping("/api/v1/tasks")
public class TaskController {
  private final TaskService service;

  public TaskController(TaskService service) {
    this.service = service;
  }

  @PostMapping
  public ResponseEntity<TaskResponse> submit(@RequestBody SubmitTaskRequest request) {
    var result = service.submitTask(request);
    return ResponseEntity.status(result.created() ? 202 : 200)
        .location(URI.create("/api/v1/tasks/" + result.id()))
        .body(service.findTask(result.id()));
  }

  @GetMapping("/{id}")
  public TaskResponse get(@PathVariable UUID id) {
    return service.findTask(id);
  }

  @GetMapping("/{id}/attempts")
  public List<TaskAttemptResponse> history(@PathVariable UUID id) {
    return service.findAttemptHistory(id);
  }

  @PostMapping("/{id}/cancel")
  public TaskResponse cancel(@PathVariable UUID id) {
    service.cancelTask(id);
    return service.findTask(id);
  }
}
