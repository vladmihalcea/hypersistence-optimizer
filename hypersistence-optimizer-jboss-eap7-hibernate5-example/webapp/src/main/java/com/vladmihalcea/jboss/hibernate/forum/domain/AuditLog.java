package com.vladmihalcea.jboss.hibernate.forum.domain;

import javax.persistence.*;

import java.time.LocalDateTime;

/**
 * Records what a workflow did, e.g., from a nested ({@code REQUIRES_NEW}) transaction that must survive the
 * rollback of the outer one, or from the message-driven bean that reviews a post.
 *
 * @author Vlad Mihalcea
 */
@Entity(name = "AuditLog")
@Table(name = "audit_log")
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;

    @Column(name = "workflow_id")
    private String workflowId;

    private String message;

    @Column(name = "created_on")
    private LocalDateTime createdOn = LocalDateTime.now();

    public Long getId() {
        return id;
    }

    public String getWorkflowId() {
        return workflowId;
    }

    public AuditLog setWorkflowId(String workflowId) {
        this.workflowId = workflowId;
        return this;
    }

    public String getMessage() {
        return message;
    }

    public AuditLog setMessage(String message) {
        this.message = message;
        return this;
    }

    public LocalDateTime getCreatedOn() {
        return createdOn;
    }
}
