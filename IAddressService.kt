package com.example.dtek.model

import android.content.Context
import kotlinx.coroutines.flow.StateFlow

interface IAddressService {
    fun getAddresses(): StateFlow<List<Address>>
    fun removeAddress(context: Context, address: Address)
    fun addAddress(context: Context, address: Address)
    fun readAddresses(context: Context)

    fun getCities(): List<String>
    fun getStreets(city: String): List<String>
    suspend fun getBuildings(city: String, street: String): List<String>

    // Показує у вікні «Діагностика» сирі дані сервера для адреси
    suspend fun showInfo(address: Address)

    companion object {
        fun get(): IAddressService = ViewControl
    }
}
