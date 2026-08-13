package com.xtfcg.orchestraresearch.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/research")
//@RequiredArgsConstructor
public class ResearchController {

    private final ChatClient chatClient;

    public ResearchController(ChatClient.Builder chatClientBuilder) {
        this.chatClient = chatClientBuilder
                .defaultSystem("你是一个博学的智能助手，请用中文回答问题。")
                .build();
    }


    @GetMapping("/hello")
    public String hello(@RequestParam(value = "msg", defaultValue = "你好，请介绍一下自己") String msg) {
        return chatClient.prompt()
                .user(msg)
                .call()
                .content();
    }
}
