package io.agentgateway.controlplane.api;

import io.agentgateway.controlplane.api.dto.AgentRouteRequest;
import io.agentgateway.controlplane.api.dto.ModelRouteRequest;
import io.agentgateway.controlplane.api.dto.ToolRouteRequest;
import io.agentgateway.controlplane.domain.AgentRouteEntity;
import io.agentgateway.controlplane.domain.ModelRouteEntity;
import io.agentgateway.controlplane.domain.ToolRouteEntity;
import io.agentgateway.controlplane.service.RouteService;
import io.agentgateway.controlplane.service.SnapshotService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/admin/v1/routes")
@RequiredArgsConstructor
public class AdminRouteController {

    private final RouteService routeService;
    private final SnapshotService snapshotService;

    @GetMapping("/agents")
    public List<AgentRouteEntity> listAgentRoutes() {
        return routeService.listAgentRoutes();
    }

    @PostMapping("/agents")
    public ResponseEntity<AgentRouteEntity> createAgentRoute(
            @Valid @RequestBody AgentRouteRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        AgentRouteEntity entity = routeService.createAgentRoute(request, actor);
        snapshotService.publish();
        return ResponseEntity.status(HttpStatus.CREATED).body(entity);
    }

    @PutMapping("/agents/{id}")
    public AgentRouteEntity updateAgentRoute(
            @PathVariable Long id,
            @Valid @RequestBody AgentRouteRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        AgentRouteEntity entity = routeService.updateAgentRoute(id, request, actor);
        snapshotService.publish();
        return entity;
    }

    @DeleteMapping("/agents/{id}")
    public ResponseEntity<Void> deleteAgentRoute(
            @PathVariable Long id,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        routeService.deleteAgentRoute(id, actor);
        snapshotService.publish();
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/models")
    public List<ModelRouteEntity> listModelRoutes() {
        return routeService.listModelRoutes();
    }

    @PostMapping("/models")
    public ResponseEntity<ModelRouteEntity> createModelRoute(
            @Valid @RequestBody ModelRouteRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        ModelRouteEntity entity = routeService.createModelRoute(request, actor);
        snapshotService.publish();
        return ResponseEntity.status(HttpStatus.CREATED).body(entity);
    }

    @PutMapping("/models/{id}")
    public ModelRouteEntity updateModelRoute(
            @PathVariable Long id,
            @Valid @RequestBody ModelRouteRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        ModelRouteEntity entity = routeService.updateModelRoute(id, request, actor);
        snapshotService.publish();
        return entity;
    }

    @DeleteMapping("/models/{id}")
    public ResponseEntity<Void> deleteModelRoute(
            @PathVariable Long id,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        routeService.deleteModelRoute(id, actor);
        snapshotService.publish();
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/tools")
    public List<ToolRouteEntity> listToolRoutes() {
        return routeService.listToolRoutes();
    }

    @PostMapping("/tools")
    public ResponseEntity<ToolRouteEntity> createToolRoute(
            @Valid @RequestBody ToolRouteRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        ToolRouteEntity entity = routeService.createToolRoute(request, actor);
        snapshotService.publish();
        return ResponseEntity.status(HttpStatus.CREATED).body(entity);
    }

    @PutMapping("/tools/{id}")
    public ToolRouteEntity updateToolRoute(
            @PathVariable Long id,
            @Valid @RequestBody ToolRouteRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        ToolRouteEntity entity = routeService.updateToolRoute(id, request, actor);
        snapshotService.publish();
        return entity;
    }

    @DeleteMapping("/tools/{id}")
    public ResponseEntity<Void> deleteToolRoute(
            @PathVariable Long id,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        routeService.deleteToolRoute(id, actor);
        snapshotService.publish();
        return ResponseEntity.noContent().build();
    }
}
