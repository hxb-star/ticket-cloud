package com.ticketcloud.user.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.user.dto.AdminRoleView;
import com.ticketcloud.user.dto.AdminUserResponse;
import com.ticketcloud.user.dto.AssignRolesRequest;
import com.ticketcloud.user.service.RbacService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 后台 RBAC 接口。权限校验在网关完成，这里只信任网关下发的身份。
 */
@RestController
@RequestMapping("/api/admin")
public class AdminRbacController {

    private final RbacService rbacService;

    public AdminRbacController(RbacService rbacService) {
        this.rbacService = rbacService;
    }

    @GetMapping("/role/list")
    public Result<List<AdminRoleView>> roles() {
        return Result.success(rbacService.listRoles());
    }

    @GetMapping("/user/list")
    public Result<List<AdminUserResponse>> users(
            @RequestParam(required = false) String keyword) {
        return Result.success(rbacService.listUsers(keyword));
    }

    @PutMapping("/user/{id}/roles")
    public Result<Void> assignRoles(@PathVariable Long id,
                                    @Valid @RequestBody AssignRolesRequest req) {
        rbacService.assignRoles(id, req.getRoleCodes());
        return Result.success();
    }
}
