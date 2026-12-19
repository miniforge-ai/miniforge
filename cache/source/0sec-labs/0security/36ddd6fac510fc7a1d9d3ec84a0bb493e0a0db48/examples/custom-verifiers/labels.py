def coverage(output, context):
    required = context["config"]["required"]
    labels = {label.strip().lower() for label in output.split(",")}
    found = sum(label in labels for label in required)
    return {
        "score": found / len(required),
        "reason": f"{found}/{len(required)} required labels",
    }
