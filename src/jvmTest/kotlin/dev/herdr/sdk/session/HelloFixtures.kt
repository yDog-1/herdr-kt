package dev.herdr.sdk.session

internal fun helloResult(framed: Boolean = false): String =
    """{"generation":1,"framed":$framed,"version":"0.1.23","core":{"id":"c1","name":"n1"},""" +
        """"methods":[],"features":[]}"""
