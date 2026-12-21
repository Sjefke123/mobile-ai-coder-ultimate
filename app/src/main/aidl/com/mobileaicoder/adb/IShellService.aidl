package com.mobileaicoder.adb;

interface IShellService {
    // 16777114 is the transaction id Shizuku reserves for destroy()
    void destroy() = 16777114;
    String exec(String command) = 1;
}
