package com.example.dtek.internet

import androidx.annotation.WorkerThread
import com.example.dtek.model.Address

interface IDetekClient {

    @WorkerThread
    fun request(csrf : String, address: Address) : String
}