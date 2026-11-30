package com.example.dtek.model

import kotlinx.serialization.Serializable

@Serializable
data class Address(var city: String = "",
                   var street: String = "",
                   var num: String = "") {
    var startDate:String = ""
    var endDate:String = ""

    override fun toString(): String {
        return "$city///$street///$num///$startDate///$endDate"
    }
}
