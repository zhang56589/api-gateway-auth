package com.example.gateway.rbac;

import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * RBAC 角色校验器。
 *
 * <p>职责：对比客户端已携带的角色集合与路由 metadata 要求的 required-roles。</p>
 */
@Component
public class RbacChecker {

    /**
     * 校验用户是否满足所需角色（任意一个即可通过，OR 语义）。
     *
     * @param userRoles    已认证用户的角色列表（可为空）
     * @param requiredRoles 路由 metadata 要求的角色列表（可为空，表示无要求）
     * @return true=通过
     */
    public boolean hasAnyRole(List<String> userRoles, List<String> requiredRoles) {
        if (requiredRoles == null || requiredRoles.isEmpty()) {
            // 无 required-roles → 放开（仅限已认证用户，认证在上一环节已完成）
            return true;
        }
        if (userRoles == null || userRoles.isEmpty()) {
            return false;
        }
        Set<String> userSet = new HashSet<>(userRoles);
        for (String required : requiredRoles) {
            if (userSet.contains(required)) {
                return true;
            }
        }
        return false;
    }

    /** 把逗号分隔的 roles 字符串解析为 List。 */
    public List<String> parseRoles(String rolesHeaderValue) {
        if (rolesHeaderValue == null || rolesHeaderValue.isBlank()) {
            return Collections.emptyList();
        }
        List<String> list = new java.util.ArrayList<>();
        for (String r : rolesHeaderValue.split(",")) {
            String trimmed = r.trim();
            if (!trimmed.isEmpty()) {
                list.add(trimmed);
            }
        }
        return list;
    }
}
