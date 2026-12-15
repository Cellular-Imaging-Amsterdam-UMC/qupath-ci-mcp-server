---
name: qupath-ci-mcp-server
description: Connect an MCP client to the current local QuPath project and discover CI extension contracts.
---

# Mcp Server

Open CI Workflow or CI Analysis in a local project and use the Local MCP dialog to copy the setup command. Use `ci_list_skills` and `ci_read_skill` to discover installed extension instructions. Workflow tools are exposed when CI Workflow is open; the script tools are exposed when CI Analysis is open. After a project switch, reread the relevant context before mutating the project.

For a QuPath Script workflow step, read `qupath-ci-groovy` and use the workflow tools. The `GROOVY` step stores its source in the graph and applies it to the images routed to that step.

Call `workflow_run` only for one selected image. Use `workflow_context` to check `selected_image_ids`. If multiple images are selected, tell the user in chat to start the workflow with **Run workflow** in QuPath.

## Reference

https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/extensions.html#mcp-server

Read qupath-ci-trackastra before preparing TRACKASTRA workflow settings. It links existing detections on calibrated 2D time series.
