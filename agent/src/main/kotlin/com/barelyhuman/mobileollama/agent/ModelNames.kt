package com.barelyhuman.mobileollama.agent

/** What a model name may contain: letters, digits and . _ : / @ + - (for example "gpt-oss:120b" or "library/qwen3:8b"). */
const val MODEL_NAME_RULE = "Model names use letters, digits and . _ : / @ + -"

private val MODEL_NAME = Regex("[A-Za-z0-9._:/@+-]{1,200}")

/** A name that could be a model. It does not check that the server has it; a wrong one fails on the first request. */
fun isValidModelName(name: String): Boolean = MODEL_NAME.matches(name)
